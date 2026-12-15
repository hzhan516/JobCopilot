# Moving uploads off backend pod disks

Earlier releases kept uploads of a Kubernetes installation in an `emptyDir` on each backend pod. Replacing such a pod destroys its files. This release stores uploads in MinIO, so an existing installation has to be migrated once, before anything else is changed.

Compose installations are not affected: they keep their named `shared-storage` volume.

## What protects you, and what cannot

- `scripts/deploy.py up` checks the running backend pods before it touches the namespace, Secret or any manifest. While a pod uses local storage it refuses, unless this migration has been verified for exactly those pods, their current files and the same target.
- **A plain `helm upgrade`, `kubectl apply -k` or a GitOps sync cannot check files inside the cluster.** Do not run any of them against an installation that has not been migrated. Turn off automatic synchronisation first, if you use it.
- There is no way to recover an `emptyDir` after its pod is gone. After the cutover, the backup in the work directory is the only copy outside MinIO.

## Before you start

- Python 3.9+, `kubectl` access to the namespace, and the private variable file of this installation.
- A MinIO-compatible target that keeps its data (the tool refuses an in-namespace MinIO without a persistent volume claim): the in-chart MinIO with a PersistentVolumeClaim, or the endpoint you will set in `aiService.minioEndpoint`.
- A private work directory with room for all uploads. It becomes your backup.
- No HorizontalPodAutoscaler on the backend: delete it first (`kubectl delete hpa -n $NS <name>`), because scaling down destroys the removed pod's files. Add it back afterwards if you had one: the chart recreates it only when `backend.autoscaling.enabled` is set. Do not evict, drain or restart backend pods either.
- A maintenance window. From `freeze` until the cutover, uploads and file deletions fail; reads keep working.
- Let queued resume parsing finish, so that no request still points at a file on a pod disk.

Set the two values the commands share:

```bash
NS=jobcopilot
WORK=/srv/jobcopilot-upload-backup     # private, not inside a repository
```

Helm releases add `--release <release>` to **every** command, so that only that release's pods and database are read, and `--minio-service <release>-jobcopilot-minio` (`<release>-minio` when the release name contains `jobcopilot`) to `run`, `verify` and `restore`. An external endpoint needs `global.infraMode=managed`: pass `--endpoint https://storage.example` instead, and `--access-url` if this machine reaches it under another address. When PostgreSQL runs outside the cluster, pass `--keys-file` (see below).

## Steps

1. **Plan** (changes nothing). Lists every file of every replica and the object key it will get.

   ```bash
   python3 scripts/upload_migration.py plan --namespace $NS
   ```

2. **Freeze.** Makes each upload directory read-only without restarting a pod, waits for open transfers to end, and checks that nothing changes afterwards. Do not scale the backend down or restart it: that destroys the files.

   ```bash
   python3 scripts/upload_migration.py freeze --namespace $NS
   ```

3. **Copy and verify.** Downloads to the work directory, writes to MinIO, reads every object back and compares size and SHA-256, then inventories the pods once more. Run it again after any interruption; finished objects are not written twice.

   ```bash
   python3 scripts/upload_migration.py run --namespace $NS \
     --env-file private.env --work-dir $WORK
   ```

4. **Cut over with traffic paused.** Run `verify` (same arguments as `run`, see [Going back](#going-back)) immediately before: `up` checks the pods, the files and the target's volume claim, not the bytes already in the bucket. `--pause-traffic` deploys without the ingress.

   ```bash
   python3 scripts/deploy.py up --mode helm --env-file private.env \
     --namespace $NS --release jobcopilot --host <host> --image-tag <tag> --pause-traffic
   ```

5. **Read an old file through the application.** Forward the frontend and sign in with an account that owns a file uploaded before the migration; download it and compare it.

   ```bash
   kubectl port-forward -n $NS service/<frontend-service> 8080:80
   ```

6. **Resume traffic** by running the same `up` command without `--pause-traffic`.

Keep the work directory until you are satisfied; delete it afterwards, it holds user files.

## When the tool stops

| Message | What it means | What to do |
|---|---|---|
| `has different content` | Two replicas, or a pod and the target, hold different files under one key. Nothing is overwritten. | Decide which is right, remove or rename the other outside the tool, then `thaw`, `freeze`, `run`. |
| `could belong to any of` | The filesystem replaced characters such as `:` with `_`, and two database keys match one file. | Resolve the duplicate reference in the database. |
| `references ... files that no pod holds` | These files were already lost, for example by an earlier pod replacement. | Check the list. If they are truly gone, repeat `run` with the printed `--acknowledge-missing` token; it covers exactly that list. |
| `autoscaler` | A HorizontalPodAutoscaler could remove a pod and its files. | Delete it, then `freeze` and `run`. |
| `does not keep its data on a persistent volume claim` | The in-chart MinIO of this old installation uses an `emptyDir` (for example from `values-minimal.yaml`), so migrated files would be lost with its pod. | Give that MinIO a PersistentVolumeClaim first without touching the backend, or treat the installation as a development one that cannot be migrated. |
| `Cannot inspect` | An old pod is not running, so its files cannot be read or ruled out. | Get it running. If its containers never started (for example `STORAGE_TYPE=s3`), it never accepted an upload: confirm that, then delete the old backend Deployment yourself. |
| `still has upload files open` | A transfer is in flight. | Wait and run `freeze` again. |
| `changed after the migration` / `never saw` | A pod or file appeared after verification. | `freeze`, `run`, then deploy again. |

## Going back

- **Before the cutover:** `python3 scripts/upload_migration.py thaw --namespace $NS`. The old installation works as before.
- **After the cutover:** the old pods and their disks are gone, so do not roll the storage setting back. Keep `STORAGE_TYPE=minio`; earlier images can use MinIO too, so roll back images only, and only if the database version allows it (see [Database Initialization vs. Migration](DOCKER_DEPLOY.md#database-initialization-vs-migration)).
- **Objects lost in the target:** `restore` writes them back from the backup, and `verify` reads them all again. Neither overwrites an object with different content.

```bash
python3 scripts/upload_migration.py restore --namespace $NS --env-file private.env --work-dir $WORK
python3 scripts/upload_migration.py verify  --namespace $NS --env-file private.env --work-dir $WORK
```

Files left on one replica after their record was deleted through another are migrated too: `plan` lists every file, so review it for accounts that have been purged.

A file confirmed lost after `run` began stays in `$WORK/manifest.json` and makes `verify` and `restore` report it: delete its entry from that file, after checking the list the tool printed.

## Keys from a database outside the cluster

Run this against the application database and pass the output file as `--keys-file`. Each line is `known` or `required`, a tab and a key.

```sql
SELECT 'required' || chr(9) || storage_path FROM resume_versions WHERE storage_path IS NOT NULL
UNION SELECT 'known' || chr(9) || regexp_replace(split_part(file_url, 'key=', 2), '&expiry=[0-9]*$', '') FROM messages
 WHERE file_url LIKE '/api/storage/download?%'
UNION SELECT CASE state WHEN 'STORED' THEN 'required' ELSE 'known' END || chr(9) || object_key FROM stored_file;
```

Drop the last `UNION` for a database that has not been upgraded to V34 yet. Export with `psql -At` so that only the lines are written.
