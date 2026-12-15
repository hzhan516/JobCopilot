#!/usr/bin/env python3
"""Move uploads kept on backend pods' own disks into object storage, without losing any.

Releases before this one stored uploads in an emptyDir, so replacing a pod destroyed them.
`deploy.py up` refuses to touch such pods until this tool has copied and verified their files:

    plan     list the files and their object keys; changes nothing
    freeze   make every upload directory read-only, keeping the pods running
    run      copy, read back and compare, then record the proof `deploy.py up` checks
    thaw     undo the freeze (only before the cutover)
    verify   read every migrated object back from the target again
    restore  refill the target from the local backup copy

The work directory is the backup: keep it until the new release has been checked.
"""

import argparse
import datetime
import hashlib
import hmac
import json
import os
import posixpath
import re
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from collections import deque
from contextlib import contextmanager, nullcontext
from pathlib import Path
from typing import Dict, Iterator, List, NamedTuple, Optional, Set, Tuple
from urllib.parse import quote, urlsplit

from deploy import DEFAULT_UPLOAD_BUCKET, Cluster, DeployError, read_env

FORWARD_STOP_SECONDS = 10
PROOF_CONFIGMAP = "jobcopilot-upload-migration"
PROOF_VERSION = 1
APP_SELECTOR = "app.kubernetes.io/name=jobcopilot"
INSTANCE_LABEL = "app.kubernetes.io/instance"
MINIO_DATA_PATH = "/data"
# LocalFileStorageService stores these characters as "_", so a file name alone cannot give the key back.
REPLACED_CHARACTERS = re.compile(r'[:*?"<>|]')
DATED_PREFIX = re.compile(r"^\d{4}/\d{2}/\d{2}/")
DRAIN_ATTEMPTS = 30
HTTP_TIMEOUT_SECONDS = 60

# Scripts run inside the backend container; $1 is always the upload directory.
LIST_SCRIPT = """cd "$1" || exit 1
odd=$(find . ! -type f ! -type d)
if [ -n "$odd" ]; then echo "NOT-REGULAR $odd"; exit 0; fi
find . -type f -exec sha256sum {} +
find . -type f -exec stat -c 'SIZE %s %n' {} +"""
READ_SCRIPT = 'cat "$1/$2"'
# One `ls` for every process: a readlink per descriptor takes minutes on a busy host.
OPEN_SCRIPT = 'ls -l /proc/[0-9]*/fd 2>/dev/null | grep -F -- " -> $1/" || true'
FREEZE_SCRIPT = 'if [ "$(id -u)" = 0 ]; then echo ROOT; else chmod -R a-w "$1"; fi'
FROZEN_SCRIPT = """if [ "$(id -u)" != 0 ] && [ -d "$1" ] &&
   [ -z "$(find "$1" ! -type l \\( -perm -200 -o -perm -020 -o -perm -002 \\) | head -n 1)" ]; then echo FROZEN; fi"""
THAW_SCRIPT = 'chmod -R u+w "$1"'
BASE_SCRIPT = 'printf %s "${LOCAL_STORAGE_BASE_PATH:-/app/uploads}/${LOCAL_STORAGE_RESUME_PATH:-resumes}"'

Inventory = Dict[str, Tuple[int, str]]


class Pod(NamedTuple):
    name: str
    uid: str
    image: str
    storage: str
    base: str


class TrustedKeys(NamedTuple):
    """Keys the database names: `required` ones must exist, `known` ones only restore spelling."""

    known: Set[str]
    required: Set[str]


class Object(NamedTuple):
    size: int
    sha256: str
    pod: Pod
    path: str


# ─── Pods ───


def local_pods(pods) -> List[Pod]:
    return [pod for pod in pods.list() if pod.storage == "local"]


def inventory(pods, pod: Pod) -> Inventory:
    hashes, sizes = {}, {}
    for line in pods.exec(pod, LIST_SCRIPT).decode().splitlines():
        if line.startswith("NOT-REGULAR "):
            raise DeployError(f"{pod.name}: {line.split(' ', 1)[1]} is not a regular file")
        if line.startswith("\\"):
            raise DeployError(f"{pod.name}: a file name holds a line break")
        if line.startswith("SIZE "):
            _, size, path = line.split(" ", 2)
            sizes[path[2:]] = int(size)
        elif line:
            digest, path = line.split("  ", 1)
            hashes[path[2:]] = digest
    if set(hashes) != set(sizes):
        raise DeployError(f"{pod.name}: the upload directory changed while it was read")
    return {path: (sizes[path], digest) for path, digest in hashes.items()}


def digest_of(entries: Dict[str, Tuple[int, str]]) -> str:
    canonical = json.dumps(sorted((name, list(value)) for name, value in entries.items()))
    return hashlib.sha256(canonical.encode()).hexdigest()


def is_frozen(pods, pod: Pod) -> bool:
    return pods.exec(pod, FROZEN_SCRIPT).strip() == b"FROZEN"


def check_no_autoscaler(pods) -> None:
    """An autoscaler that removes a pod takes its uploads with it, frozen or not."""
    scalers = pods.autoscalers()
    if scalers:
        raise DeployError(f"Delete the backend autoscaler first ({', '.join(scalers)}): "
                          "scaling down destroys the uploads of the removed pod")


def wait_until_idle(pods, pod: Pod, pause: float) -> None:
    for attempt in range(DRAIN_ATTEMPTS if pause else 1):
        open_files = pods.exec(pod, OPEN_SCRIPT).decode().split("\n")
        if not any(open_files):
            return
        time.sleep(pause)
    raise DeployError(f"{pod.name} still has upload files open; retry when the transfer has finished")


def freeze(pods, pause: float = 1.0) -> List[Pod]:
    """Stop uploads and cleanup on every old pod without restarting any, and prove it held."""
    check_no_autoscaler(pods)
    frozen = local_pods(pods)
    for pod in frozen:
        if pods.exec(pod, FREEZE_SCRIPT).strip() == b"ROOT":
            raise DeployError(f"{pod.name} runs as root, which ignores the read-only freeze")
        if not is_frozen(pods, pod):
            raise DeployError(f"{pod.name} did not become read-only")
        wait_until_idle(pods, pod, pause)
        before = inventory(pods, pod)
        time.sleep(pause)
        if inventory(pods, pod) != before:
            raise DeployError(f"{pod.name}: files changed after the freeze")
    return frozen


def thaw(pods) -> None:
    for pod in local_pods(pods):
        pods.exec(pod, THAW_SCRIPT)


# ─── The gate deploy.py runs before changing anything ───


def guard(pods, target: Dict[str, str]) -> None:
    """Refuse any change while a pod holds uploads that are not verifiably in `target`."""
    holding = local_pods(pods)
    if not holding:
        return
    names = ", ".join(pod.name for pod in holding)
    proof = pods.read_proof()
    if proof is None or proof.get("version") != PROOF_VERSION:
        raise DeployError(
            f"Uploads live on the disk of {names} and replacing these pods would destroy them. "
            "Nothing was changed. Migrate them first: scripts/upload_migration.py plan, freeze, run "
            "(see docs/deployment/upload-migration.md)"
        )
    if proof["target"] != target:
        raise DeployError("The upload migration was verified against another target; run it again")
    if pods.data_claims(target) != proof["claims"]:
        raise DeployError("The volume behind the target is not the one that was verified; run it again")
    for pod in holding:
        source = proof["sources"].get(pod.uid)
        if source is None:
            raise DeployError(f"{pod.name} holds uploads the migration never saw; freeze and run again")
        if not is_frozen(pods, pod):
            raise DeployError(f"{pod.name} is no longer frozen; freeze and run again")
        if digest_of(inventory(pods, pod)) != source["digest"]:
            raise DeployError(f"Uploads on {pod.name} changed after the migration; freeze and run again")


# ─── Migration ───


def object_key(path: str, known: Set[str]) -> str:
    """The key the application reads for a stored file, never guessed between two candidates."""
    logical = DATED_PREFIX.sub("", path)
    matches = sorted(key for key in known
                     if posixpath.normpath(REPLACED_CHARACTERS.sub("_", key)) == logical)
    if len(matches) > 1:
        raise DeployError(f"{path} could belong to any of: {', '.join(matches)}")
    return matches[0] if matches else logical


def plan(inventories: Dict[Pod, Inventory], trusted: TrustedKeys) -> Dict[str, Object]:
    objects: Dict[str, Object] = {}
    known = trusted.known | trusted.required
    for pod, files in inventories.items():
        for path, (size, digest) in sorted(files.items()):
            key = object_key(path, known)
            seen = objects.setdefault(key, Object(size, digest, pod, path))
            if seen.sha256 != digest:
                raise DeployError(f"{key} has different content in {seen.pod.name}:{seen.path} "
                                  f"and {pod.name}:{path}; resolve it before migrating")
    return objects


def check_missing(objects: Dict[str, Object], trusted: TrustedKeys, store, acknowledged: str) -> None:
    missing = sorted(key for key in trusted.required - set(objects) if store.get(key) is None)
    if not missing:
        return
    token = hashlib.sha256("\n".join(missing).encode()).hexdigest()[:16]
    if acknowledged != token:
        raise DeployError(
            f"The database references {len(missing)} files that no pod holds:\n  "
            + "\n  ".join(missing)
            + f"\nIf they are already lost, repeat with --acknowledge-missing {token}"
        )


def write_private(path: Path, data: bytes) -> None:
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    partial = path.with_name(path.name + ".partial")
    descriptor = os.open(partial, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, "wb") as handle:
        handle.write(data)
    os.replace(partial, path)


def staged(work: Path, item: Object, pods) -> bytes:
    """The backup copy of one file; an earlier, complete download is reused."""
    path = work / "objects" / item.sha256
    if path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest() == item.sha256:
        return path.read_bytes()
    data = pods.exec(item.pod, READ_SCRIPT, item.path)
    if hashlib.sha256(data).hexdigest() != item.sha256:
        raise DeployError(f"{item.pod.name}:{item.path} changed or arrived incomplete")
    write_private(path, data)
    return data


def differs(existing: bytes, digest: str) -> bool:
    return hashlib.sha256(existing).hexdigest() != digest


def put_verified(store, key: str, data: bytes, digest: str) -> None:
    """Write once, then compare what the target returns; ETags are not proof of content."""
    existing = store.get(key)
    if existing is None:
        store.put(key, data)
        existing = store.get(key)
    if existing is None or len(existing) != len(data) or differs(existing, digest):
        raise DeployError(f"{key} has different content in the target; it was not overwritten")


def copy_objects(pods, store, work: Path, objects: Dict[str, Object]) -> None:
    for key, item in objects.items():
        existing = store.get(key)
        if existing is not None and differs(existing, item.sha256):
            raise DeployError(f"{key} has different content in the target; nothing was written")
    # The key to file map is written first so that a partial run can still be restored from.
    # Earlier entries stay: a pod that has disappeared since leaves only its backup behind.
    manifest = manifest_of(work) if (work / "manifest.json").is_file() else {}
    manifest.update((key, [item.size, item.sha256]) for key, item in objects.items())
    write_private(work / "manifest.json", json.dumps(manifest, indent=1).encode())
    for key, item in objects.items():
        put_verified(store, key, staged(work, item, pods), item.sha256)


def frozen_inventories(pods) -> Dict[Pod, Inventory]:
    check_no_autoscaler(pods)
    holding = local_pods(pods)
    for pod in holding:
        if not is_frozen(pods, pod):
            raise DeployError(f"{pod.name} is not frozen; run the freeze step first")
    return {pod: inventory(pods, pod) for pod in holding}


def migrate(pods, store, target: Dict[str, str], work: Path, trusted: TrustedKeys,
            acknowledged: str = "") -> dict:
    before = frozen_inventories(pods)
    if not before:
        raise DeployError("No backend pod keeps uploads on its own disk; there is nothing to migrate")
    claims = pods.data_claims(target)
    try:
        objects = plan(before, trusted)
        check_missing(objects, trusted, store, acknowledged)
        copy_objects(pods, store, work, objects)
    except (OSError, subprocess.CalledProcessError) as error:
        raise DeployError(f"Copy interrupted: {error}. Run the same command again to resume") from None
    if frozen_inventories(pods) != before:
        raise DeployError("The pods or their files changed during the copy; freeze and run again")
    proof = {
        "version": PROOF_VERSION,
        "target": target,
        "claims": claims,
        "sources": {pod.uid: {"pod": pod.name, "image": pod.image, "files": len(files),
                              "digest": digest_of(files)} for pod, files in before.items()},
        "objects": len(objects),
        "manifest": digest_of({key: (item.size, item.sha256) for key, item in objects.items()}),
    }
    pods.write_proof(proof)
    return proof


def manifest_of(work: Path) -> Dict[str, List]:
    path = work / "manifest.json"
    if not path.is_file():
        raise DeployError(f"No manifest in {work}")
    return json.loads(path.read_text())


def verify(store, work: Path) -> int:
    manifest = manifest_of(work)
    bad = []
    for key, (size, digest) in manifest.items():
        data = store.get(key)
        if data is None or len(data) != size or differs(data, digest):
            bad.append(key)
    if bad:
        raise DeployError("Missing or different in the target: " + ", ".join(bad))
    return len(manifest)


def restore(store, work: Path) -> int:
    manifest = manifest_of(work)
    untaken = []
    for key, (_, digest) in manifest.items():
        backup = work / "objects" / digest
        if not backup.is_file():
            untaken.append(key)
            continue
        data = backup.read_bytes()
        if differs(data, digest):
            raise DeployError(f"The backup of {key} is damaged")
        put_verified(store, key, data, digest)
    if untaken:
        raise DeployError("The backup of " + ", ".join(untaken) + " was never taken; "
                          "everything else was restored")
    return len(manifest)


# ─── Cluster and object store ───


class ClusterPods:
    def __init__(self, cluster: Cluster, release: str = "") -> None:
        self.cluster, self.release = cluster, release

    def _selector(self, component: str) -> str:
        owner = f"{INSTANCE_LABEL}={self.release}" if self.release else APP_SELECTOR
        return f"{owner},app.kubernetes.io/component={component}"

    def _items(self, kind: str, selector: str = "") -> List[dict]:
        chosen = ["-l", selector] if selector else []
        listed = self.cluster.find(kind, "-n", self.cluster.namespace, *chosen)
        return (listed or {}).get("items", [])

    def _command(self, *arguments: str) -> List[str]:
        return self.cluster.base + list(arguments)

    def exec(self, pod: Pod, script: str, *arguments: str) -> bytes:
        return self._run_in(pod.name, "backend", script, pod.base, *arguments)

    def _run_in(self, pod: str, container: str, script: str, *arguments: str) -> bytes:
        """An empty container name means the pod's main one, which releases name differently."""
        chosen = ["-c", container] if container else []
        command = self._command("exec", "-n", self.cluster.namespace, pod, *chosen,
                                "--", "sh", "-c", script, "sh", *arguments)
        result = subprocess.run(command, capture_output=True)
        if result.returncode != 0:
            lines = result.stderr.decode(errors="replace").strip().splitlines()
            raise DeployError(f"Cannot inspect {pod}: {lines[-1] if lines else 'exec failed'}")
        return result.stdout

    def _storage_type(self, item: dict) -> str:
        """An explicit value in the pod spec is certain; anything else is asked of the process."""
        for entry in item["spec"]["containers"][0].get("env", []):
            if entry["name"] == "STORAGE_TYPE" and entry.get("value"):
                return entry["value"].lower()
        value = self._run_in(item["metadata"]["name"], "backend", 'printf %s "$STORAGE_TYPE"')
        return value.decode().lower() or "minio"

    def _pod(self, item: dict) -> Pod:
        name, spec = item["metadata"]["name"], item["spec"]["containers"][0]
        storage = self._storage_type(item)
        base = self._run_in(name, "backend", BASE_SCRIPT).decode() if storage == "local" else ""
        return Pod(name, item["metadata"]["uid"], spec["image"], storage, base)

    def list(self) -> List[Pod]:
        items = self._items("pods", self._selector("backend"))
        releases = sorted({item["metadata"].get("labels", {}).get(INSTANCE_LABEL, "") for item in items})
        if not self.release and len(releases) > 1:
            raise DeployError(f"Several installations share this namespace ({', '.join(releases)}); "
                              "pass --release")
        # A pod that never started, or has ended, holds no upload directory.
        return [self._pod(item) for item in items
                if item.get("status", {}).get("phase") not in ("Pending", "Succeeded", "Failed")]

    def autoscalers(self) -> List[str]:
        """Autoscalers that can change how many backend pods there are."""
        backends = {item["metadata"]["name"]
                    for item in self._items("deployments", self._selector("backend"))}
        return [item["metadata"]["name"] for item in self._items("hpa")
                if item["spec"]["scaleTargetRef"]["name"] in backends
                and item["spec"].get("minReplicas", 1) != item["spec"]["maxReplicas"]]

    def data_claims(self, target: Dict[str, str]) -> Optional[List[str]]:
        """The claims holding the target's data, or None when the target is not in this namespace."""
        labels = (urlsplit(target["endpoint"]).hostname or "").split(".")
        if len(labels) > 1 and labels[1] != self.cluster.namespace:
            return None
        service = self.cluster.find("service", labels[0], "-n", self.cluster.namespace)
        if not service:
            return None
        selector = ",".join(f"{key}={value}" for key, value in service["spec"]["selector"].items())
        claims = [claim for pod in self._items("pods", selector) for claim in self._claims_of(pod["spec"])]
        if not claims:
            raise DeployError(f"No persistent volume holds the data of service {labels[0]}")
        return sorted(claims)

    def _claims_of(self, spec: dict) -> List[str]:
        mounted = {mount["name"] for container in spec["containers"]
                   for mount in container.get("volumeMounts", []) if mount["mountPath"] == MINIO_DATA_PATH}
        volumes = [volume for volume in spec.get("volumes", []) if volume["name"] in mounted]
        if not volumes or any("persistentVolumeClaim" not in volume for volume in volumes):
            raise DeployError("The target does not keep its data on a persistent volume claim; "
                              "uploads moved there would be lost when its pod is replaced")
        return [self.cluster.find("persistentvolumeclaim", volume["persistentVolumeClaim"]["claimName"],
                                  "-n", self.cluster.namespace)["metadata"]["uid"] for volume in volumes]

    def read_proof(self) -> Optional[dict]:
        found = self.cluster.find("configmap", PROOF_CONFIGMAP, "-n", self.cluster.namespace)
        return json.loads(found["data"]["proof"]) if found else None

    def write_proof(self, proof: dict) -> None:
        self.cluster.apply(json.dumps({
            "apiVersion": "v1", "kind": "ConfigMap",
            "metadata": {"name": PROOF_CONFIGMAP, "namespace": self.cluster.namespace},
            "data": {"proof": json.dumps(proof)},
        }))

    def trusted_keys(self) -> TrustedKeys:
        items = self._items("pods", self._selector("postgres"))
        if not items:
            raise DeployError("No PostgreSQL pod here; export the keys and pass --keys-file")
        name = items[0]["metadata"]["name"]
        query = 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -v ON_ERROR_STOP=1 -c "$1"'
        tracked = self._run_in(name, "", query,
                               "SELECT to_regclass('public.stored_file') IS NOT NULL").strip() == b"t"
        sql = KEYS_SQL + (TRACKED_KEYS_SQL if tracked else "")
        return parse_keys(self._run_in(name, "", query, sql).decode())


KEYS_SQL = """SELECT 'required' || chr(9) || storage_path FROM resume_versions WHERE storage_path IS NOT NULL
UNION SELECT 'known' || chr(9) || regexp_replace(split_part(file_url, 'key=', 2), '&expiry=[0-9]*$', '')
 FROM messages
 WHERE file_url LIKE '/api/storage/download?%'"""
TRACKED_KEYS_SQL = """
UNION SELECT CASE state WHEN 'STORED' THEN 'required' ELSE 'known' END || chr(9) || object_key FROM stored_file"""


def parse_keys(text: str) -> TrustedKeys:
    keys = TrustedKeys(set(), set())
    for line in filter(None, text.splitlines()):
        kind, _, key = line.partition("\t")
        if kind not in ("known", "required") or not key:
            raise DeployError("Keys must be lines of 'known' or 'required', a tab and the object key")
        getattr(keys, kind).add(key)
    return keys


class S3Store:
    """The four calls of the S3 API the migration needs, signed with AWS signature version 4."""

    REGION = "us-east-1"

    def __init__(self, endpoint: str, access_key: str, secret_key: str, bucket: str) -> None:
        self.endpoint, self.host = endpoint.rstrip("/"), urlsplit(endpoint).netloc
        self.access_key, self.secret_key, self.bucket = access_key, secret_key, bucket

    def _signature_headers(self, method: str, path: str, payload: str) -> Dict[str, str]:
        now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        headers = {"host": self.host, "x-amz-content-sha256": payload, "x-amz-date": now}
        signed = ";".join(sorted(headers))
        canonical = "\n".join([method, path, ""] + [f"{k}:{headers[k]}" for k in sorted(headers)]
                              + ["", signed, payload])
        scope = f"{now[:8]}/{self.REGION}/s3/aws4_request"
        to_sign = "\n".join(["AWS4-HMAC-SHA256", now, scope,
                             hashlib.sha256(canonical.encode()).hexdigest()])
        key = ("AWS4" + self.secret_key).encode()
        for part in (now[:8], self.REGION, "s3", "aws4_request"):
            key = hmac.new(key, part.encode(), hashlib.sha256).digest()
        signature = hmac.new(key, to_sign.encode(), hashlib.sha256).hexdigest()
        headers["Authorization"] = (f"AWS4-HMAC-SHA256 Credential={self.access_key}/{scope}, "
                                    f"SignedHeaders={signed}, Signature={signature}")
        return headers

    def _request(self, method: str, path: str, data: bytes = b"") -> Tuple[int, bytes]:
        headers = self._signature_headers(method, path, hashlib.sha256(data).hexdigest())
        request = urllib.request.Request(self.endpoint + path, data=data if method == "PUT" else None,
                                         headers=headers, method=method)
        try:
            with urllib.request.urlopen(request, timeout=HTTP_TIMEOUT_SECONDS) as response:
                return response.status, response.read()
        except urllib.error.HTTPError as error:
            return error.code, b""

    def _path(self, key: str = "") -> str:
        return f"/{self.bucket}" + (f"/{quote(key, safe='/-_.~')}" if key else "")

    def ensure_bucket(self) -> None:
        if self._request("HEAD", self._path())[0] == 200:
            return
        status = self._request("PUT", self._path())[0]
        if status not in (200, 409):
            raise DeployError(f"Cannot create the upload bucket (HTTP {status})")

    def get(self, key: str) -> Optional[bytes]:
        status, body = self._request("GET", self._path(key))
        if status == 404:
            return None
        if status != 200:
            raise DeployError(f"Cannot read {key} from the target (HTTP {status})")
        return body

    def put(self, key: str, data: bytes) -> None:
        status = self._request("PUT", self._path(key), data)[0]
        if status != 200:
            raise DeployError(f"Cannot write {key} to the target (HTTP {status})")


@contextmanager
def forwarded(cluster: Cluster, service: str) -> Iterator[str]:
    """The URL of an in-cluster service for as long as the block runs."""
    # Its own session: "sudo" only relays a signal that comes from outside its process group.
    process = subprocess.Popen(
        cluster.base + ["port-forward", "-n", cluster.namespace, f"service/{service}", ":9000"],
        stdout=subprocess.PIPE, text=True, start_new_session=True,
    )
    try:
        found = re.search(r"127\.0\.0\.1:(\d+)", process.stdout.readline())
        if not found:
            raise DeployError(f"Cannot port-forward to service {service}")
        # kubectl prints a line per connection and blocks once nobody reads them.
        threading.Thread(target=lambda: deque(process.stdout, maxlen=0), daemon=True).start()
        yield f"http://127.0.0.1:{found[1]}"
    finally:
        # SIGTERM, which "sudo" passes on; SIGKILL would orphan the kubectl it started.
        process.terminate()
        process.wait(timeout=FORWARD_STOP_SECONDS)


# ─── Command line ───


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("command", choices=("plan", "freeze", "run", "thaw", "verify", "restore"))
    parser.add_argument("--namespace", default="jobcopilot")
    parser.add_argument("--release", default="", help="Helm release name; limits every step to its pods")
    parser.add_argument("--kubectl", default="kubectl", help='e.g. "sudo -n kubectl"')
    parser.add_argument("--env-file", type=Path, help="variable file: MinIO keys and bucket")
    parser.add_argument("--work-dir", type=Path, help="private directory for the backup and manifest")
    parser.add_argument("--minio-service", default="jobcopilot-minio",
                        help="in-cluster MinIO service; the Helm release name prefixes it")
    parser.add_argument("--endpoint", help="compatible endpoint the backend will use, instead of the service")
    parser.add_argument("--access-url", help="the same endpoint as reachable from this machine")
    parser.add_argument("--keys-file", type=Path, help="keys exported from a database outside the cluster")
    parser.add_argument("--acknowledge-missing", default="", help="token printed with the missing list")
    return parser


@contextmanager
def open_store(args: argparse.Namespace, cluster: Cluster) -> Iterator[Tuple[S3Store, dict]]:
    if not args.env_file or not args.work_dir:
        raise DeployError(f"{args.command} needs --env-file and --work-dir")
    env = read_env(args.env_file)
    target = {"endpoint": args.endpoint or f"http://{args.minio_service}:9000",
              "bucket": env.get("MINIO_BUCKET_NAME") or DEFAULT_UPLOAD_BUCKET}
    direct = args.access_url or args.endpoint
    with nullcontext(direct) if direct else forwarded(cluster, args.minio_service) as url:
        yield S3Store(url, env["MINIO_ACCESS_KEY"], env["MINIO_SECRET_KEY"], target["bucket"]), target


def show_plan(pods: ClusterPods, args: argparse.Namespace) -> None:
    inventories = {pod: inventory(pods, pod) for pod in local_pods(pods)}
    trusted = parse_keys(args.keys_file.read_text()) if args.keys_file else pods.trusted_keys()
    objects = plan(inventories, trusted)
    for pod, files in inventories.items():
        print(f"{pod.name} ({pod.uid}): {len(files)} files under {pod.base}")
    for key, item in sorted(objects.items()):
        print(f"  {item.size:>10}  {item.sha256[:12]}  {item.pod.name}:{item.path} -> {key}")
    missing = trusted.required - set(objects)
    print(f"{len(objects)} objects; {len(missing)} referenced keys are on no pod")


def transfer(args: argparse.Namespace, cluster: Cluster, pods: ClusterPods) -> None:
    with open_store(args, cluster) as (store, target):
        if args.command == "verify":
            print(f"{verify(store, args.work_dir)} objects match the manifest")
            return
        store.ensure_bucket()
        if args.command == "restore":
            print(f"{restore(store, args.work_dir)} objects are in the target")
            return
        trusted = parse_keys(args.keys_file.read_text()) if args.keys_file else pods.trusted_keys()
        proof = migrate(pods, store, target, args.work_dir, trusted, args.acknowledge_missing)
        print(f"Verified {proof['objects']} objects from {len(proof['sources'])} pods. "
              "Keep the pods frozen and run deploy.py up now")


def execute(args: argparse.Namespace) -> None:
    cluster = Cluster(args.kubectl, args.namespace)
    pods = ClusterPods(cluster, args.release)
    if args.command == "plan":
        show_plan(pods, args)
    elif args.command == "freeze":
        print(f"Frozen: {', '.join(pod.name for pod in freeze(pods)) or 'no pod holds uploads'}")
    elif args.command == "thaw":
        thaw(pods)
        print("Upload directories are writable again; any recorded proof no longer applies")
    else:
        transfer(args, cluster, pods)


def main(argv: Optional[List[str]] = None) -> int:
    try:
        execute(build_parser().parse_args(argv))
    except (DeployError, OSError) as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
