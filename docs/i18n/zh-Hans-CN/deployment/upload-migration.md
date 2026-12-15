# 把上传文件从后端 Pod 磁盘迁出

此前的版本把 Kubernetes 安装的上传文件存放在每个后端 Pod 的 `emptyDir` 中。替换这样的 Pod 会销毁其中的文件。本版本把上传文件存放在 MinIO 中，因此现有安装需要在改动任何东西之前迁移一次。

Compose 安装不受影响：继续使用命名卷 `shared-storage`。

## 能保护什么，不能保护什么

- `scripts/deploy.py up` 在修改命名空间、Secret 或任何清单之前检查正在运行的后端 Pod。只要有 Pod 使用本地存储就拒绝，除非针对这些 Pod、它们当前的文件和同一个目标完成过本迁移的校验。
- **直接执行 `helm upgrade`、`kubectl apply -k` 或 GitOps 同步无法检查集群内的文件。** 对尚未迁移的安装不要执行其中任何一个。若使用自动同步，请先关闭。
- `emptyDir` 所属的 Pod 一旦消失就无法恢复。切换之后，工作目录中的备份是 MinIO 之外唯一的副本。

## 开始之前

- Python 3.9+、对该命名空间的 `kubectl` 访问权限，以及本安装的私有变量文件。
- 一个持久保存数据的兼容 MinIO 目标（命名空间内没有 PersistentVolumeClaim 的 MinIO 会被工具拒绝）：图表内置、带 PersistentVolumeClaim 的 MinIO，或你将在 `aiService.minioEndpoint` 中设置的端点。
- 一个有足够空间存放全部上传文件的私有工作目录，它就是你的备份。
- 后端没有 HorizontalPodAutoscaler：请先删除（`kubectl delete hpa -n $NS <name>`），缩容会销毁被移除 Pod 上的文件，之后请自行加回：仅当设置了 `backend.autoscaling.enabled` 时，图表才会重新创建它。也不要驱逐、排空或重启后端 Pod。
- 一个维护窗口。从 `freeze` 到切换完成之间，上传和删除文件会失败；读取不受影响。
- 让排队中的简历解析先完成，避免仍有请求指向 Pod 磁盘上的文件。

设置各命令共用的两个值：

```bash
NS=jobcopilot
WORK=/srv/jobcopilot-upload-backup     # 私有目录，不要放在仓库内
```

Helm release 需要在**每一条**命令后追加 `--release <release>`，使工具只读取该 release 的 Pod 和数据库；并在 `run`、`verify`、`restore` 后追加 `--minio-service <release>-jobcopilot-minio`（release 名称包含 `jobcopilot` 时为 `<release>-minio`）。外部端点要求 `global.infraMode=managed`：改用 `--endpoint https://storage.example`；若本机访问它的地址不同，再加 `--access-url`。PostgreSQL 在集群外运行时传 `--keys-file`（见下文）。

## 步骤

1. **计划**（不修改任何东西）。列出每个副本的每个文件以及它将得到的对象键。

   ```bash
   python3 scripts/upload_migration.py plan --namespace $NS
   ```

2. **冻结。** 在不重启 Pod 的情况下把各上传目录设为只读，等待未完成的传输结束，并确认之后没有任何变化。不要缩容或重启后端：那会销毁文件。

   ```bash
   python3 scripts/upload_migration.py freeze --namespace $NS
   ```

3. **复制并校验。** 下载到工作目录、写入 MinIO、逐个读回对象比较大小和 SHA-256，然后再次清点各 Pod。任何中断后重新执行即可；已完成的对象不会重复写入。

   ```bash
   python3 scripts/upload_migration.py run --namespace $NS \
     --env-file private.env --work-dir $WORK
   ```

4. **暂停流量进行切换。** 切换前先执行 `verify`（参数与 `run` 相同，见[回退](#回退)）：`up` 检查 Pod、文件和目标的卷声明，不检查桶里已有的内容。`--pause-traffic` 部署时不带 ingress。

   ```bash
   python3 scripts/deploy.py up --mode helm --env-file private.env \
     --namespace $NS --release jobcopilot --host <host> --image-tag <tag> --pause-traffic
   ```

5. **通过应用读取一个旧文件。** 转发前端端口，用拥有迁移前上传文件的账号登录，下载并比对。

   ```bash
   kubectl port-forward -n $NS service/<frontend-service> 8080:80
   ```

6. **恢复流量**：去掉 `--pause-traffic` 再执行一次同样的 `up` 命令。

确认无误之前保留工作目录；之后删除它，其中是用户文件。

## 工具停止时

| 提示 | 含义 | 处理 |
|---|---|---|
| `has different content` | 两个副本，或某个 Pod 与目标，在同一个键下有不同内容的文件。不会覆盖任何内容。 | 决定以哪个为准，在工具之外删除或改名另一个，然后依次 `thaw`、`freeze`、`run`。 |
| `could belong to any of` | 文件系统把 `:` 等字符替换成了 `_`，两个数据库键对应同一个文件。 | 在数据库中消除重复引用。 |
| `references ... files that no pod holds` | 这些文件早已丢失，例如在更早的 Pod 替换中。 | 核对清单。确实已丢失时，带上打印出的 `--acknowledge-missing` 令牌重新执行 `run`；它只对应这份清单。 |
| `autoscaler` | HorizontalPodAutoscaler 可能移除 Pod 及其文件。 | 删除它，然后 `freeze`、`run`。 |
| `does not keep its data on a persistent volume claim` | 这个旧安装的内置 MinIO 使用 `emptyDir`（例如来自 `values-minimal.yaml`），迁入的文件会随它的 Pod 一起丢失。 | 先在不改动后端的情况下给该 MinIO 配上 PersistentVolumeClaim，或者把它视为无法迁移的开发安装。 |
| `Cannot inspect` | 某个旧 Pod 没有运行，无法读取或排除其中的文件。 | 让它运行起来。若其容器从未启动过（例如 `STORAGE_TYPE=s3`），它从未接收过上传：确认后自行删除旧的后端 Deployment。 |
| `still has upload files open` | 仍有传输进行中。 | 稍等后重新执行 `freeze`。 |
| `changed after the migration` / `never saw` | 校验之后出现了新的 Pod 或文件。 | 执行 `freeze`、`run`，再部署。 |

## 回退

- **切换之前：** `python3 scripts/upload_migration.py thaw --namespace $NS`。旧安装恢复原状。
- **切换之后：** 旧 Pod 及其磁盘已经不存在，不要回退存储设置。保持 `STORAGE_TYPE=minio`；旧镜像也能使用 MinIO，因此只回退镜像，且仅当数据库版本允许时（见[数据库初始化与迁移](DOCKER_DEPLOY.md#数据库初始化与迁移)）。
- **目标中丢失对象：** `restore` 从备份写回，`verify` 重新读取全部对象。两者都不会覆盖内容不同的对象。

```bash
python3 scripts/upload_migration.py restore --namespace $NS --env-file private.env --work-dir $WORK
python3 scripts/upload_migration.py verify  --namespace $NS --env-file private.env --work-dir $WORK
```

记录经由另一个副本删除、文件仍留在某个副本上的情况，这些文件也会被迁移：`plan` 列出每个文件，请对照已清除的账号检查。

在 `run` 开始后才确认丢失的文件会留在 `$WORK/manifest.json` 中，使 `verify` 和 `restore` 报错：核对工具打印的清单后，从该文件中删除对应条目。

## 从集群外的数据库导出键

对应用数据库执行下面的语句，把输出文件作为 `--keys-file` 传入。每行是 `known` 或 `required`、一个制表符和一个键。

```sql
SELECT 'required' || chr(9) || storage_path FROM resume_versions WHERE storage_path IS NOT NULL
UNION SELECT 'known' || chr(9) || regexp_replace(split_part(file_url, 'key=', 2), '&expiry=[0-9]*$', '') FROM messages
 WHERE file_url LIKE '/api/storage/download?%'
UNION SELECT CASE state WHEN 'STORED' THEN 'required' ELSE 'known' END || chr(9) || object_key FROM stored_file;
```

数据库尚未升级到 V34 时去掉最后一个 `UNION`。用 `psql -At` 导出，使文件中只有数据行。
