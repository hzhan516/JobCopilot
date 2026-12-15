"""Behaviour tests for the guarded move of pod-local uploads into object storage.

Pods are temporary directories and the in-pod shell scripts really run against them.
"""

import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import deploy  # noqa: E402
import upload_migration as migration  # noqa: E402
from deploy import DeployError  # noqa: E402

TARGET = {"endpoint": "http://jobcopilot-minio:9000", "bucket": "resumes"}


class FakePods:
    """Backend pods whose upload directory is a local temporary directory."""

    def __init__(self, test: unittest.TestCase) -> None:
        self.test, self.pods, self.proof = test, {}, None
        self.scalers, self.claims = [], ["claim-1"]

    def add(self, name: str, files: dict, storage: str = "local") -> Path:
        directory = tempfile.TemporaryDirectory()
        self.test.addCleanup(directory.cleanup)
        base = Path(directory.name) / "resumes"
        base.mkdir()
        self.test.addCleanup(lambda: subprocess.run(["chmod", "-R", "u+w", str(base)], check=True))
        for path, text in files.items():
            (base / path).parent.mkdir(parents=True, exist_ok=True)
            (base / path).write_text(text)
        self.pods[name] = migration.Pod(name, f"uid-{name}", "backend:old", storage, str(base))
        return base

    def list(self) -> list:
        return list(self.pods.values())

    def exec(self, pod, script: str, *arguments: str) -> bytes:
        return subprocess.run(["sh", "-c", script, "sh", pod.base, *arguments],
                              capture_output=True, check=True).stdout

    def autoscalers(self) -> list:
        return self.scalers

    def data_claims(self, target: dict):
        return self.claims

    def read_proof(self):
        return self.proof

    def write_proof(self, proof: dict) -> None:
        self.proof = json.loads(json.dumps(proof))


class MemoryStore:
    def __init__(self) -> None:
        self.objects, self.fail_after, self.corrupt = {}, None, False

    def get(self, key: str):
        data = self.objects.get(key)
        return None if data is None else (data + b"!" if self.corrupt else data)

    def put(self, key: str, data: bytes) -> None:
        if self.fail_after == 0:
            raise OSError("connection lost")
        if self.fail_after is not None:
            self.fail_after -= 1
        self.objects[key] = data


class MigrationCase(unittest.TestCase):
    def setUp(self) -> None:
        self.pods, self.store = FakePods(self), MemoryStore()
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.work = Path(directory.name)

    def two_replicas(self) -> tuple:
        first = self.pods.add("a", {"u1/resume.pdf": "one", "shared.txt": "same"})
        second = self.pods.add("b", {"2025/01/02/u2/old.pdf": "two", "shared.txt": "same"})
        return first, second

    def move(self, known=(), required=(), acknowledged: str = "") -> dict:
        migration.freeze(self.pods, pause=0)
        return migration.migrate(self.pods, self.store, TARGET, self.work,
                                 migration.TrustedKeys(set(known), set(required)), acknowledged)

    def refused(self, *args, **kwargs) -> str:
        with self.assertRaises(DeployError) as raised:
            self.move(*args, **kwargs)
        self.assertIsNone(self.pods.proof, "no proof after a failed migration")
        return str(raised.exception)

    def guard(self, target: dict = TARGET) -> None:
        migration.guard(self.pods, target)


class GuardTest(MigrationCase):
    def test_pod_local_uploads_block_the_change_and_stay_untouched(self) -> None:
        first, _ = self.two_replicas()

        with self.assertRaisesRegex(DeployError, "upload_migration"):
            self.guard()

        self.assertEqual((first / "u1/resume.pdf").read_text(), "one")
        self.assertTrue((first / "u1/resume.pdf").stat().st_mode & stat.S_IWUSR)

    def test_pods_that_already_use_object_storage_pass(self) -> None:
        self.pods.add("new", {}, storage="minio")

        self.guard()

    def test_a_verified_migration_of_exactly_these_frozen_pods_passes(self) -> None:
        self.two_replicas()
        self.move()

        self.guard()

    def test_the_proof_covers_no_other_target(self) -> None:
        self.two_replicas()
        self.move()

        for changed in ({"bucket": "other"}, {"endpoint": "http://elsewhere:9000"}):
            with self.subTest(changed=changed), self.assertRaisesRegex(DeployError, "target"):
                self.guard({**TARGET, **changed})

    def test_the_proof_covers_no_pod_created_later(self) -> None:
        self.two_replicas()
        self.move()
        self.pods.add("c", {"late.txt": "late"})

        with self.assertRaisesRegex(DeployError, "c"):
            self.guard()

    def test_a_thawed_or_late_written_pod_blocks_again(self) -> None:
        first, _ = self.two_replicas()
        self.move()
        migration.thaw(self.pods)

        with self.assertRaisesRegex(DeployError, "frozen"):
            self.guard()

        (first / "late.txt").write_text("late")
        migration.freeze(self.pods, pause=0)
        with self.assertRaisesRegex(DeployError, "changed"):
            self.guard()


class FreezeTest(MigrationCase):
    def test_a_frozen_pod_accepts_no_upload_overwrite_or_delete(self) -> None:
        first, _ = self.two_replicas()

        migration.freeze(self.pods, pause=0)

        for attempt in (lambda: (first / "new.txt").write_text("x"),
                        lambda: (first / "u1/resume.pdf").write_text("x"),
                        lambda: (first / "u1/resume.pdf").unlink()):
            with self.assertRaises(PermissionError):
                attempt()

    def test_an_upload_still_in_flight_stops_the_freeze(self) -> None:
        first, _ = self.two_replicas()
        with (first / "u1/resume.pdf").open("a"):
            with self.assertRaisesRegex(DeployError, "open"):
                migration.freeze(self.pods, pause=0)


class CopyTest(MigrationCase):
    def test_every_replica_is_copied_under_the_keys_the_application_reads(self) -> None:
        self.two_replicas()

        self.move()

        self.assertEqual(self.store.objects,
                         {"u1/resume.pdf": b"one", "shared.txt": b"same", "u2/old.pdf": b"two"})
        self.assertEqual(set(self.pods.proof["sources"]), {"uid-a", "uid-b"})

    def test_characters_the_filesystem_replaced_come_back_from_the_database_key(self) -> None:
        self.pods.add("a", {"conversations/c/1_a_b.txt": "x"})

        self.move(known={"conversations/c/1_a:b.txt"})

        self.assertEqual(list(self.store.objects), ["conversations/c/1_a:b.txt"])

    def test_two_database_keys_for_one_file_are_not_guessed_between(self) -> None:
        self.pods.add("a", {"k_1": "x"})

        self.assertIn("k_1", self.refused(known={"k:1", "k?1"}))

    def test_one_key_with_different_content_is_never_overwritten(self) -> None:
        self.pods.add("a", {"k": "first"})
        self.pods.add("b", {"k": "second"})

        self.assertIn("different content", self.refused())
        self.assertEqual(self.store.objects, {})

    def test_a_target_object_with_other_content_is_kept(self) -> None:
        self.pods.add("a", {"k": "new"})
        self.store.objects["k"] = b"already there"

        self.assertIn("different content", self.refused())
        self.assertEqual(self.store.objects["k"], b"already there")

    def test_a_referenced_file_that_no_pod_holds_blocks_until_that_list_is_acknowledged(self) -> None:
        self.pods.add("a", {"k": "x"})

        message = self.refused(required={"k", "gone.pdf"})

        self.assertIn("gone.pdf", message)
        token = message.split("--acknowledge-missing ")[1].split()[0]
        self.move(required={"k", "gone.pdf"}, acknowledged=token)

    def test_an_interrupted_copy_resumes_and_a_rerun_changes_nothing(self) -> None:
        self.two_replicas()
        self.store.fail_after = 1
        self.assertIn("connection lost", self.refused())

        self.store.fail_after = None
        self.move()
        self.move()

        self.assertEqual(len(self.store.objects), 3)

    def test_a_read_back_that_differs_leaves_no_proof(self) -> None:
        self.two_replicas()
        self.store.corrupt = True

        self.refused()

    def test_a_file_that_appears_during_the_copy_leaves_no_proof(self) -> None:
        first, _ = self.two_replicas()
        put = self.store.put

        def put_then_write_late(key: str, data: bytes) -> None:
            put(key, data)
            if (first / "late.txt").exists():
                return
            os.chmod(first, 0o755)
            (first / "late.txt").write_text("late")
            os.chmod(first / "late.txt", 0o444)
            os.chmod(first, 0o555)

        self.store.put = put_then_write_late

        self.assertIn("changed", self.refused())

    def test_a_link_inside_the_upload_directory_is_refused(self) -> None:
        first, _ = self.two_replicas()
        (first / "link").symlink_to("/etc/hostname")

        with self.assertRaisesRegex(DeployError, "not a regular file"):
            self.move()

    def test_the_backup_copy_can_refill_an_emptied_target_and_is_private(self) -> None:
        self.two_replicas()
        self.move()
        self.store.objects.clear()

        migration.restore(self.store, self.work)

        self.assertEqual(len(self.store.objects), 3)
        for path in self.work.rglob("*"):
            self.assertEqual(path.stat().st_mode & 0o077, 0, path)


class ReplicaAndTargetTest(MigrationCase):
    def test_an_autoscaler_that_could_remove_a_pod_stops_freeze_and_copy(self) -> None:
        first, _ = self.two_replicas()
        self.pods.scalers = ["jobcopilot-backend"]

        with self.assertRaisesRegex(DeployError, "autoscaler"):
            migration.freeze(self.pods, pause=0)
        self.assertTrue((first / "u1/resume.pdf").stat().st_mode & stat.S_IWUSR)

        self.pods.scalers = []
        migration.freeze(self.pods, pause=0)
        self.pods.scalers = ["jobcopilot-backend"]
        with self.assertRaisesRegex(DeployError, "autoscaler"):
            migration.migrate(self.pods, self.store, TARGET, self.work,
                              migration.TrustedKeys(set(), set()))

    def test_a_rerun_after_a_pod_disappeared_still_restores_its_files(self) -> None:
        self.two_replicas()
        self.move()
        del self.pods.pods["b"]
        self.move()
        self.store.objects.clear()

        migration.restore(self.store, self.work)

        self.assertEqual(self.store.objects["u2/old.pdf"], b"two")

    def test_a_backup_that_was_never_taken_is_reported(self) -> None:
        self.pods.add("a", {"k": "x"})
        self.move()
        next((self.work / "objects").iterdir()).unlink()

        with self.assertRaisesRegex(DeployError, "backup of k"):
            migration.restore(self.store, self.work)

    def test_a_replaced_target_volume_voids_the_proof(self) -> None:
        self.two_replicas()
        self.move()
        self.pods.claims = ["claim-2"]

        with self.assertRaisesRegex(DeployError, "volume"):
            self.guard()


class PartialBackupTest(MigrationCase):
    def lost_entry(self) -> None:
        self.pods.add("a", {"kept": "x"})
        self.move()
        manifest = json.loads((self.work / "manifest.json").read_text())
        manifest = {"gone": [1, "0" * 64], **manifest}  # listed first: a stop there would skip "kept"
        (self.work / "manifest.json").write_text(json.dumps(manifest))
        self.store.objects.clear()

    def test_restore_refills_everything_it_can_before_naming_what_it_cannot(self) -> None:
        self.lost_entry()

        with self.assertRaisesRegex(DeployError, "gone"):
            migration.restore(self.store, self.work)

        self.assertEqual(self.store.objects, {"kept": b"x"})

    def test_verify_names_every_object_that_is_missing(self) -> None:
        self.lost_entry()
        self.store.objects["kept"] = b"x"
        manifest = json.loads((self.work / "manifest.json").read_text())
        manifest["gone2"] = [1, "1" * 64]
        (self.work / "manifest.json").write_text(json.dumps(manifest))

        with self.assertRaisesRegex(DeployError, r"gone.*gone2"):
            migration.verify(self.store, self.work)


def cluster_with(objects: dict) -> "migration.ClusterPods":
    """A ClusterPods whose lookups are answered by `objects`, keyed by resource kind."""
    class Answering(deploy.Cluster):
        def find(self, *args: str):
            self.asked.append(args)
            return objects.get(args[0])

    cluster = Answering("kubectl", "ns")
    cluster.asked = []
    return migration.ClusterPods(cluster)


def minio_pod(volume: dict) -> dict:
    return {"items": [{"spec": {
        "containers": [{"volumeMounts": [{"name": "data", "mountPath": "/data"}]}],
        "volumes": [{"name": "data", **volume}]}}]}


class TargetVolumeTest(unittest.TestCase):
    SERVICE = {"spec": {"selector": {"app": "minio"}}}

    def test_an_in_cluster_target_must_keep_its_data_on_a_claim(self) -> None:
        pods = cluster_with({"service": self.SERVICE, "pods": minio_pod({"emptyDir": {}})})

        with self.assertRaisesRegex(DeployError, "persistent"):
            pods.data_claims(TARGET)

    def test_the_claim_behind_the_target_is_identified(self) -> None:
        pods = cluster_with({
            "service": self.SERVICE, "pods": minio_pod({"persistentVolumeClaim": {"claimName": "data-0"}}),
            "persistentvolumeclaim": {"metadata": {"uid": "claim-uid"}}})

        self.assertEqual(pods.data_claims(TARGET), ["claim-uid"])

    def test_an_endpoint_outside_the_namespace_is_the_operators_to_keep(self) -> None:
        self.assertIsNone(cluster_with({}).data_claims({"endpoint": "https://store.example.com"}))


class ReleaseScopeTest(unittest.TestCase):
    def selectors(self, pods: "migration.ClusterPods") -> list:
        return [args[args.index("-l") + 1] for args in pods.cluster.asked if "-l" in args]

    def test_a_named_release_reads_only_its_own_pods_and_database(self) -> None:
        pods = cluster_with({"pods": {"items": []}})
        pods.release = "one"

        pods.list()
        with self.assertRaises(DeployError):
            pods.trusted_keys()

        self.assertEqual(self.selectors(pods), [
            "app.kubernetes.io/instance=one,app.kubernetes.io/component=backend",
            "app.kubernetes.io/instance=one,app.kubernetes.io/component=postgres"])

    def test_several_releases_are_never_mixed(self) -> None:
        def item(release: str) -> dict:
            return {
            "metadata": {"name": release, "uid": release,
                         "labels": {"app.kubernetes.io/instance": release}},
            "status": {"phase": "Running"},
            "spec": {"containers": [{"image": "i", "env": [{"name": "STORAGE_TYPE", "value": "minio"}]}]}}

        with self.assertRaisesRegex(DeployError, "--release"):
            cluster_with({"pods": {"items": [item("one"), item("two")]}}).list()

    def test_only_autoscalers_that_can_change_the_backend_count(self) -> None:
        def scaler(name: str, target: str, low: int, high: int) -> dict:
            return {
            "metadata": {"name": name},
            "spec": {"scaleTargetRef": {"name": target}, "minReplicas": low, "maxReplicas": high}}
        pods = cluster_with({
            "deployments": {"items": [{"metadata": {"name": "jc-backend"}}]},
            "hpa": {"items": [scaler("scales", "jc-backend", 1, 3), scaler("fixed", "jc-backend", 2, 2),
                              scaler("other", "jc-ai", 1, 3)]}})

        self.assertEqual(pods.autoscalers(), ["scales"])


class ClusterAccessTest(unittest.TestCase):
    def forwarder(self, directory: Path) -> "deploy.Cluster":
        script = directory / "kubectl"
        script.write_text(
            "#!/bin/sh\n"
            f"trap 'touch {directory}/terminated; exit 0' TERM\n"
            "echo 'Forwarding from 127.0.0.1:12345 -> 9000'\n"
            "i=0; while [ $i -lt 4000 ]; do echo 'Handling connection for 12345'; i=$((i+1)); done\n"
            f"touch {directory}/drained\n"
            "while :; do sleep 0.05; done\n"
        )
        script.chmod(0o700)
        return deploy.Cluster(str(script), "ns")

    def wait_for(self, path: Path) -> bool:
        deadline = time.monotonic() + 5
        while not path.exists() and time.monotonic() < deadline:
            time.sleep(0.02)
        return path.exists()

    def test_a_forward_keeps_serving_and_is_asked_to_stop(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)

            with migration.forwarded(self.forwarder(directory), "minio") as url:
                self.assertEqual(url, "http://127.0.0.1:12345")
                # Unread output would fill the pipe and stall every later connection.
                self.assertTrue(self.wait_for(directory / "drained"))

            # SIGKILL would leave the kubectl behind a "sudo" running, so it must be SIGTERM.
            self.assertTrue((directory / "terminated").exists())

    def test_the_database_is_read_whatever_its_container_is_called(self) -> None:
        commands = []

        def record(command: list, **kwargs) -> subprocess.CompletedProcess:
            commands.append(command)
            answer = b"f" if "to_regclass" in command[-1] else b""
            return subprocess.CompletedProcess(command, 0, stdout=answer, stderr=b"")

        pods = migration.ClusterPods(deploy.Cluster("kubectl", "ns"))
        listed = {"items": [{"metadata": {"name": "jc-postgres-0"}}]}
        with mock.patch.object(deploy.Cluster, "find", return_value=listed), \
                mock.patch.object(migration.subprocess, "run", side_effect=record):
            pods.trusted_keys()

        self.assertEqual(len(commands), 2)
        self.assertNotIn("-c", commands[0][:commands[0].index("--")])


if __name__ == "__main__":
    unittest.main()
