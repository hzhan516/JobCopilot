# 用一份私有变量文件部署

`scripts/deploy.py` 用同一份私有变量文件，通过 Docker Compose、Helm 或纯 YAML + Kustomize 安装或升级 JobCopilot，无需编辑任何模板。需要 Python 3.9+；Compose 还需要 `docker-compose`，集群部署需要 `kubectl`（使用 chart 时还需要 `helm`）。

## 新环境

内部凭据只生成一次。文件创建时仅所有者可读，且永远不会被覆盖；部署、升级和重试都不会重新生成。随后填入 AI 提供商的密钥（以及其他可选项）。每行一个 `KEY=VALUE`，不加引号。该文件按纯文本读取，绝不会被执行。

```bash
python3 scripts/deploy.py init --env-file private.env --admin-email you@example.com
```

## 三条命令

```bash
python3 scripts/deploy.py up --mode compose --env-file private.env --build

python3 scripts/deploy.py up --mode helm --env-file private.env \
  --namespace jobcopilot --release jobcopilot --host jobcopilot.local --image-tag <tag>

python3 scripts/deploy.py up --mode yaml --env-file private.env \
  --namespace jobcopilot --host jobcopilot.local --image-tag <tag>
```

把 `up` 换成 `validate`，即可只检查变量文件并渲染模板，不做任何变更。`helm` 和 `yaml` 需要集群节点能够拉取或已经持有镜像 `<前缀>jobcopilot-{backend,ai-service,frontend}:<标签>`（`--image-prefix` 默认 `localhost/`）。

## 目标参数

| 参数 | 适用路径 | 含义 |
|---|---|---|
| `--project` | Compose | 项目名，同时作为容器名前缀（默认 `jobcopilot`） |
| `--namespace`、`--release` | Helm、YAML | 命名空间和 Helm release |
| `--host` | Helm、YAML | Ingress 主机名 |
| `--image-prefix`、`--image-tag` | 全部 | 要运行的镜像；加 `--build` 时由 Compose 构建 |
| `--kubectl`、`--helm` | Helm、YAML | 要执行的命令，例如 `"sudo -n kubectl"` |
| `--values` | Compose、Helm | 额外的 Compose override 或 Helm values 文件 |
| `--secret-name` | Helm、YAML | Kubernetes Secret 名称（默认 `jobcopilot-secrets`；YAML 清单固定使用该名称） |
| `--pause-traffic` | Helm、YAML | 部署时不带 ingress，用于在用户回来之前核对迁移 |

## 变量

每个凭据只填一次，其他名称由部署模板派生，不要重复填写同一个值；别名与来源值不一致的文件会被拒绝。下表中的键全部必填。

| 变量 | 派生名称 | 使用方 | 敏感 |
|---|---|---|---|
| `ADMIN_EMAIL` | - | backend | 否 |
| `ADMIN_PASSWORD` | - | backend | 是 |
| `JWT_SECRET` | - | backend | 是 |
| `INTERNAL_API_KEY` | - | backend, AI service, AI worker | 是 |
| `POSTGRES_DB` | `SPRING_DATASOURCE_URL` | PostgreSQL, backend | 否 |
| `POSTGRES_USER` | `SPRING_DATASOURCE_USERNAME` | PostgreSQL, backend | 否 |
| `POSTGRES_PASSWORD` | `SPRING_DATASOURCE_PASSWORD` | PostgreSQL, backend | 是 |
| `RABBITMQ_USERNAME` | `SPRING_RABBITMQ_USERNAME`, `RABBITMQ_DEFAULT_USER` | RabbitMQ, backend, AI service, AI worker | 否 |
| `RABBITMQ_PASSWORD` | `SPRING_RABBITMQ_PASSWORD`, `RABBITMQ_DEFAULT_PASS` | RabbitMQ, backend, AI service, AI worker | 是 |
| `REDIS_PASSWORD` | `REDISCLI_AUTH` | Redis, backend, AI service, AI worker | 是 |
| `MINIO_ACCESS_KEY` | `MINIO_ROOT_USER` | MinIO, backend, AI service, AI worker | 否 |
| `MINIO_SECRET_KEY` | `MINIO_ROOT_PASSWORD` | MinIO, backend, AI service, AI worker | 是 |
| `MINIO_MODEL_BUCKET` | - | AI service, AI worker | 否 |
| `LLM_TEXT_MODEL` | - | AI service, AI worker | 否 |

另外，`LLM_TEXT_MODEL` 的提供商前缀要求对应密钥（`gemini/` 需要 `GEMINI_API_KEY`，`openai/` 需要 `OPENAI_API_KEY`，`anthropic/` 需要 `ANTHROPIC_API_KEY`，`vertex_ai/` 需要 `VERTEX_CREDENTIALS`）。`.env.example` 中其余变量均为可选。shell 环境变量不会覆盖所选文件。

## 值的去向

- **Compose**：脚本写出 `<变量文件>.d/`（仅所有者可访问），后端与 AI 进程各一个文件，每个容器只拿到它会读取的变量。执行 `docker compose ... down` 时需要它；其中的秘密与变量文件相同。
- **Helm 与 YAML**：脚本创建命名空间和一个只含规范键名的 Secret，再以 `secrets.existingSecret`（Helm）或清单中的 Secret 引用（YAML）部署。仅 Compose 使用的设置和容器网络地址不会写入。

## 哪个值生效

| 设置 | Compose | Helm 与 YAML |
|---|---|---|
| 运行模式 | `SPRING_PROFILES_ACTIVE`（默认 `dev`）同时决定 Spring profile 和 AI 进程的 `ENV` | 同一个键；未填写时以 chart 或清单中的值为准。若 Helm values 已设为非 `dev` 的值而文件与之矛盾，则拒绝部署 |
| 上传文件存储 | 命名卷（`STORAGE_TYPE=local`） | 固定为 MinIO。其他 `STORAGE_TYPE` 一律拒绝：模板不提供共享卷，后端也没有 `s3` 或 `oss` 适配器 |
| Broker 地址 | 网络内服务 | 图表内置服务，或 `backend.managed.rabbitmqHost` 与 `rabbitmqPort`。文件中不同的 `RABBITMQ_HOST`、`RABBITMQ_PORT` 会被拒绝 |

生产模式（`prod`）必须提供 `INTERNAL_API_KEY`；`JWT_ACCESS_EXPIRATION` 不填时为一小时，填入开发模式的 24 小时有效期会被拒绝。会让运行中的生产安装退回开发模式的部署将被拒绝，除非文件中写明 `SPRING_PROFILES_ACTIVE=dev`。

## 托管服务（仅 Helm）

在 values 文件中设置 `global.infraMode=managed`。此时图表还需要：

- `backend.managed.postgresUrl`、`rabbitmqHost`、`rabbitmqPort`、`redisHost`、`redisPort`。只支持默认虚拟主机上的明文 AMQP：不支持 TLS、`amqps` 和自定义虚拟主机。
- `aiService.minioEndpoint`：兼容 MinIO 的端点，且必须持久保存数据。
- `postgres`、`rabbitmq`、`redis`、`minio` 各自的 `networkPolicy.managed.<service>.peers`：CIDR，或命名空间选择器加 Pod 选择器。
- 当端口不是 `5432` 和 `443` 时，设置 `networkPolicy.managed.postgres.port` 与 `minio.port`。网络策略匹配目标实际监听的端口，`:9000` 的端点需要 `minio.port: 9000`。端口填错时，AI 服务会一直等待存储、不记录任何错误，也不会变为就绪。

后端只在启动时创建上传桶。若当时端点不可达，就绪探针仍会通过，但所有上传都会失败：端点可达后请重启后端。

## 重启范围

部署只重启读取到变更值的工作负载；没有变更时不重启任何东西。在修改任何工作负载之前，待完成的重启会记录在 Secret 上。若滚动更新失败或被中断，排除原因后再次执行同一条命令：它会完成记录的重启，并且仅在新 Pod 就绪后清除记录。

## 从将上传文件存放在 Pod 磁盘的版本升级

此前的 Kubernetes 安装把上传文件存放在 `emptyDir` 中。在文件迁出之前，`up` 会拒绝替换这些 Pod：请在执行 `helm upgrade`、`kubectl apply` 或 GitOps 同步**之前**，按[把上传文件从后端 Pod 磁盘迁出](upload-migration.md)操作。

## 拒绝条件与迁移方法

- Compose 数据卷的凭据没有记录（缺少之前运行生成的 `<env-file>.d/<project>/compose.env`），或记录与变量文件不一致。把实际部署值写入文件，并带一次 `--credentials-rotated`。
- 必填键缺失或为空、别名冲突，或密码仍是旧版自带的默认值（`resume_pass`、`guest`、`minioadmin`）。此前版本自带这些默认值：先在运行中的数据存储里修改（PostgreSQL 用 `ALTER USER`，RabbitMQ 用 `rabbitmqctl change_password`；MinIO 和 Redis 重启时采用新值），把新值写入文件，并带一次 `--credentials-rotated`。
- 会跳过或伪造迁移的数据库升级设置：`FLYWAY_BASELINE_ON_MIGRATE=true`、`FLYWAY_BASELINE_VERSION`，或 `prod` 下的 `SPRING_FLYWAY_ENABLED=false`。删除这些行；见[数据库初始化与迁移](DOCKER_DEPLOY.md#数据库初始化与迁移)。
- 非本工具创建的命名空间。仅当该命名空间确属本次安装时才使用 `--adopt-namespace`。
- 现有 Secret 中的凭据与文件不一致。请把已部署的值复制到文件中；脚本不会替你轮换凭据。
- 数据卷存在但找不到创建它们时使用的 Secret。从 chart 自管 Secret 迁移时传 `--previous-secret <旧名称>`，脚本比对凭据后写入新 Secret。
- 任何情况下都不删除卷、账号或 Secret。
