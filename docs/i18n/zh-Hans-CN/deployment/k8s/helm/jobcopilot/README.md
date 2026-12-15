# JobCopilot Helm Chart

> [English](../../../../../../deployment/k8s/helm/jobcopilot/README.md) | [简体中文](README.md) | [繁體中文](../../../../../zh-Hant-TW/deployment/k8s/helm/jobcopilot/README.md)

## 概览

此 Helm chart 用于在 Kubernetes 上部署完整的 JobCopilot 平台。

## 安装

### 前置条件

```bash
# 如需依赖 chart，可添加 bitnami 仓库（可选）
# helm repo add bitnami https://charts.bitnami.com/bitnami
# helm repo update
```

### 快速安装

任何凭据都没有默认值。请先创建 Secret（见下文方式 2），或使用 [`scripts/deploy.py`](../../../one-file-deploy.md) 一步完成。之后的安装命令需带 `--set namespace.create=false --set secrets.existingSecret=jobcopilot-secrets`。

```bash
# 先创建命名空间
kubectl create namespace jobcopilot

# 使用默认值安装（内置中间件，dev profile）
helm install jobcopilot . \
  --namespace jobcopilot

# 生产安装（托管中间件）
helm install jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-production.yaml

# 最小资源安装（kind/minikube）
helm install jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-minimal.yaml
```

### 升级

若运行中的后端把上传文件存放在 Pod 磁盘上（本版本之前的发布），请[先迁移](../../../upload-migration.md)：`helm upgrade` 无法发现，会直接销毁这些文件。[`scripts/deploy.py`](../../../one-file-deploy.md) 会在修改任何内容之前检查。

```bash
helm upgrade jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-production.yaml
```

### 升级已有数据卷

`dev` profile 不执行迁移，PostgreSQL 初始化脚本也只在空数据卷上运行。发布新版 backend 之前，请在仓库根目录补建新增的表（可重复执行）；这些表不存在时 backend 会一直处于 NotReady。请按你的 release 或 overlay 调整命名空间和 Pod 名。

```bash
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl exec -i -n jobcopilot jobcopilot-postgres-0 -- \
    psql -v ON_ERROR_STOP=1 -U resume_user -d resume_assistant \
    < "backend/app/src/main/resources/db/migration/$f"
done
```

### 卸载

```bash
helm uninstall jobcopilot --namespace jobcopilot
# 注意：PVC 默认不会删除，以避免数据丢失
kubectl delete pvc -n jobcopilot -l app.kubernetes.io/name=jobcopilot
```

---

## 配置

首个管理员账号是必填项（缺失时后端拒绝启动，`helm template` 也会失败）：使用方式一时设置 `secrets.adminEmail` 和 `secrets.adminPassword`；使用方式二时在自建 Secret 中加入 `ADMIN_EMAIL` 和 `ADMIN_PASSWORD`。密码应在安装时传入或来自密钥管理系统，不要提交到仓库。

### 关键参数

| 参数 | 说明 | 默认值 |
|------|------|--------|
| `global.infraMode` | 中间件模式：`embedded` 或 `managed` | `embedded` |
| `secrets.existingSecret` | 使用预创建 Secret，而不是 Helm 管理的 Secret | `""` |
| `ingress.host` | Ingress 域名 | `jobcopilot.local` |
| `ingress.tls.enabled` | 启用 TLS | `false` |
| `ingress.className` | 控制器对应的 IngressClass（`nginx.*` 注解仅对 ingress-nginx 生效） | `traefik` |
| `networkPolicy.llmEgress.ports` | AI 服务与 Worker 可访问任意主机的 TCP 端口（外部 LLM 供应商）；`[]` 表示关闭 | `[443]` |
| `networkPolicy.llmEgress.cidrs` | 将该出站限制在这些 CIDR | `[]`（任意） |
| `backend.replicaCount` | 后端副本数 | `1` |
| `backend.springProfilesActive` | Spring profile | `dev` |
| `backend.storageType` | 文件存储；Kubernetes 仅支持 `minio` | `minio` |
| `aiService.replicaCount` | AI 服务副本数 | `1` |
| `aiService.llmEmbeddingDimension` | 嵌入向量维度 | `1536` |
| `aiWorker.enabled` | 部署后台 AI worker | `true` |
| `aiWorker.replicaCount` | AI worker 副本数 | `1` |
| `postgres.enabled` | 部署 PostgreSQL StatefulSet | `true` |
| `rabbitmq.enabled` | 部署 RabbitMQ StatefulSet | `true` |
| `redis.enabled` | 部署 Redis StatefulSet | `true` |
| `minio.enabled` | 在 embedded 模式部署 MinIO 模型制品存储 | `true` |

### 完整 Values 参考

所有可配置项见 [`values.yaml`](../../../../../../deployment/k8s/helm/jobcopilot/values.yaml)。

---

网络策略只放行 `traefik` 命名空间中带 `app.kubernetes.io/name: traefik` 标签的 Pod，或 `ingress-nginx` 命名空间中的 `ingress-nginx`。如果控制器部署在别处（k3s 的 Traefik 位于 `kube-system`），请修改 `networkPolicy.ingressControllers`（Helm）或 `base/network-policies.yaml` 中的两个来源条目。

## Secret 管理

### 方案 1：Helm 管理 Secret（仅开发）

直接在 values 中设置密钥：

```yaml
secrets:
  jwtSecret: "your-secret"
  postgresPassword: "your-password"
```

必须提供全部凭据（`jwtSecret`、`internalApiKey`、`postgresPassword`、`rabbitmqPassword`、`redisPassword`、`storage.minioAccessKey`、`storage.minioSecretKey`、`adminEmail`、`adminPassword`），否则 `helm template` 失败。这样设置的值会保存在 Helm release 中，只适合一次性环境。

### 方案 2：预创建 Secret（生产推荐）

自动方式见 [`scripts/deploy.py`](../../../one-file-deploy.md)。也可以用同一份变量文件手工创建 Secret：

```bash
kubectl create namespace jobcopilot
```

```bash
# 在仓库根目录执行。<variable-file> 为不加引号的 KEY=VALUE 行。
(umask 077; grep -E '^(ADMIN_EMAIL|ADMIN_PASSWORD|JWT_SECRET|INTERNAL_API_KEY|POSTGRES_DB|POSTGRES_USER|POSTGRES_PASSWORD|RABBITMQ_USERNAME|RABBITMQ_PASSWORD|REDIS_PASSWORD|MINIO_ACCESS_KEY|MINIO_SECRET_KEY|LLM_TEXT_MODEL|GEMINI_API_KEY|OPENAI_API_KEY|OPENAI_API_BASE|ANTHROPIC_API_KEY)=' <variable-file> > secret.env)
kubectl create secret generic jobcopilot-secrets --namespace=jobcopilot --from-env-file=secret.env
rm secret.env
```

```bash
helm install jobcopilot ./docs/deployment/k8s/helm/jobcopilot --namespace jobcopilot \
  --set namespace.create=false --set secrets.existingSecret=jobcopilot-secrets \
  --set-file postgres.initSql=backend/app/src/main/resources/db/init.sql
```

Chart 把资源放在 `namespace.name`（默认 `jobcopilot`），而不是 Release 的 `--namespace`。要使用其他命名空间，请在三条命令中一并替换，并额外传入 `--set namespace.name=<命名空间>`。

### 方案 3：External Secrets Operator

```yaml
secrets:
  existingSecret: "jobcopilot-eso-secret"
```

可配置 ESO 从 AWS Secrets Manager、Azure Key Vault 或 GCP Secret Manager 同步密钥。

---

## PostgreSQL 初始化

当 `global.infraMode=embedded` 时，chart 会把 `init.sql` 和 `init-db.sh` 挂载到 PostgreSQL Pod。初始化脚本会：

1. 创建所有表（users、resumes、jobs、conversations 等）
2. 启用 `pgvector` 扩展
3. 将 `vector(1536)` 替换为配置的维度
4. 在维度 <= 2000 时创建 HNSW 索引

提供 `init.sql`：

```bash
helm install jobcopilot . \
  --set-file postgres.initSql=../../../backend/app/src/main/resources/db/init.sql
```

生产环境使用 `managed` 模式时，Flyway 会自动处理迁移。

---

## GCP Vertex AI 凭据

挂载 GCP 服务账号密钥：

```bash
# Base64 编码密钥文件
export GCP_CREDS_B64=$(base64 -w 0 /path/to/gcp-service-account.json)

helm install jobcopilot . \
  --set secrets.gcpCredentialsJson="$GCP_CREDS_B64"
```

chart 会创建独立 Secret，并以只读卷挂载到 `/app/credentials/gcp-service-account.json`。

---

## 验证 Chart

```bash
# Lint
helm lint . --set secrets.existingSecret=jobcopilot-secrets

# 只渲染模板，不安装
helm template jobcopilot . \
  --set secrets.existingSecret=jobcopilot-secrets \
  -f values.yaml \
  -f values-production.yaml > rendered.yaml

# 使用验证脚本
../../scripts/validate-manifests.sh
```

---

## 自定义镜像

```yaml
global:
  imageRegistry: "ghcr.io/<owner>/jobcopilot/"

backend:
  image:
    repository: jobcopilot-backend
    tag: "v1.2.3"

aiService:
  image:
    repository: jobcopilot-ai-service
    tag: "v1.2.3"

aiWorker:
  image:
    repository: jobcopilot-ai-service
    tag: "v1.2.3"

frontend:
  image:
    repository: jobcopilot-frontend
    tag: "v1.2.3"
```

---

## 高可用

生产高可用建议：

1. 使用**托管中间件**（`global.infraMode=managed`）：RDS/Cloud SQL、Amazon MQ/MemoryStore
2. 启用 **HPA**（`backend.autoscaling.enabled=true`、`aiService.autoscaling.enabled=true`）
3. 启用 **PDB**（`pdb.enabled=true`）
4. 为所有无状态服务运行多个副本
5. 使用 anti-affinity 规则把 Pod 分散到不同节点（必要时加入 values）

该 chart 不会在 Kubernetes 内构建 PostgreSQL/RabbitMQ/Redis 高可用集群。
如需内置高可用，可考虑：

- PostgreSQL: [CloudNativePG](https://cloudnative-pg.io/)
- RabbitMQ: [RabbitMQ Cluster Operator](https://www.rabbitmq.com/kubernetes/operator/operator-overview)
- Redis: [Redis Operator](https://github.com/OT-CONTAINER-KIT/redis-operator)

## 从旧版 chart 升级

旧版 chart 把 PostgreSQL 数据留在容器的临时存储上，而不是 PVC 上。任何 Pod 重建（包括本次升级）都会丢弃数据，因此必须在升级前导出。

```bash
# 以下名称假设 release 为 `jobcopilot`、命名空间为 `jobcopilot`，请按实际情况调整。使用 Argo CD 时先关闭自动同步。
# 1. 停止所有写数据库的工作负载。
kubectl -n jobcopilot scale deploy jobcopilot-backend jobcopilot-ai-service jobcopilot-ai-worker --replicas=0
# 2. 从旧 Pod 导出数据库。
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- pg_dump -U resume_user -Fc resume_assistant > backup.dump
# 3. 升级。Helm 会恢复副本数，因此需要再次停写。
helm upgrade jobcopilot . -n jobcopilot -f <your-values.yaml>
kubectl -n jobcopilot scale deploy jobcopilot-backend jobcopilot-ai-service jobcopilot-ai-worker --replicas=0
kubectl -n jobcopilot rollout status statefulset/jobcopilot-postgres
# 4. 还原到空库：新卷已经写入过种子数据。
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- dropdb -U resume_user --force resume_assistant
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- createdb -U resume_user resume_assistant
kubectl -n jobcopilot exec -i jobcopilot-postgres-0 -c postgresql -- pg_restore -U resume_user -d resume_assistant --exit-on-error < backup.dump
# 备份里是旧表结构。补上缺少的表，否则新后端一直无法 Ready。
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl -n jobcopilot exec -i jobcopilot-postgres-0 -c postgresql -- psql -v ON_ERROR_STOP=1 -U resume_user -d resume_assistant \
    < "$(git rev-parse --show-toplevel)/backend/app/src/main/resources/db/migration/$f"
done
# 5. 再次执行同一条 `helm upgrade` 恢复副本数，然后重新开启 Argo CD 自动同步。
```
