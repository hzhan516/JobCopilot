# JobCopilot Helm Chart

> [English](../../../../../../deployment/k8s/helm/jobcopilot/README.md) | [简体中文](../../../../../zh-Hans-CN/deployment/k8s/helm/jobcopilot/README.md) | [繁體中文](README.md)

## 概覽

此 Helm chart 用於在 Kubernetes 上部署完整的 JobCopilot 平台。

## 安裝

### 前置條件

```bash
# 如需依賴 chart，可新增 bitnami 倉庫（可選）
# helm repo add bitnami https://charts.bitnami.com/bitnami
# helm repo update
```

### 快速安裝

```bash
# 先建立命名空間
kubectl create namespace jobcopilot

# 使用預設值安裝（內建中介軟體，dev profile）
helm install jobcopilot . \
  --namespace jobcopilot

# 生產安裝（託管中介軟體）
helm install jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-production.yaml

# 最小資源安裝（kind/minikube）
helm install jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-minimal.yaml
```

### 升級

```bash
helm upgrade jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-production.yaml
```

### 升級既有資料卷

`dev` profile 不執行遷移，PostgreSQL 初始化腳本也只在空的資料卷上執行。部署新版 backend 之前，請在儲存庫根目錄補建新增的資料表（可重複執行）；這些資料表不存在時 backend 會一直處於 NotReady。請依你的 release 或 overlay 調整命名空間和 Pod 名稱。

```bash
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl exec -i -n jobcopilot jobcopilot-postgres-0 -- \
    psql -v ON_ERROR_STOP=1 -U resume_user -d resume_assistant \
    < "backend/app/src/main/resources/db/migration/$f"
done
```

### 解除安裝

```bash
helm uninstall jobcopilot --namespace jobcopilot
# 注意：PVC 預設不會刪除，以避免資料遺失
kubectl delete pvc -n jobcopilot -l app.kubernetes.io/name=jobcopilot
```

---

## 配置

首個管理員帳號是必填項（缺失時後端拒絕啟動，`helm template` 也會失敗）：使用方式一時設定 `secrets.adminEmail` 和 `secrets.adminPassword`；使用方式二時在自建 Secret 中加入 `ADMIN_EMAIL` 和 `ADMIN_PASSWORD`。密碼應在安裝時傳入或來自密鑰管理系統，不要提交到儲存庫。

### 關鍵參數

| 參數 | 說明 | 預設值 |
|------|------|--------|
| `global.infraMode` | 中介軟體模式：`embedded` 或 `managed` | `embedded` |
| `secrets.existingSecret` | 使用預先建立的 Secret，而不是 Helm 管理的 Secret | `""` |
| `ingress.host` | Ingress 網域 | `jobcopilot.local` |
| `ingress.tls.enabled` | 啟用 TLS | `false` |
| `ingress.className` | 控制器對應的 IngressClass（`nginx.*` 註解僅對 ingress-nginx 生效） | `traefik` |
| `networkPolicy.llmEgress.ports` | AI 服務與 Worker 可存取任意主機的 TCP 連接埠（外部 LLM 供應商）；`[]` 表示關閉 | `[443]` |
| `networkPolicy.llmEgress.cidrs` | 將該出站限制在這些 CIDR | `[]`（任意） |
| `backend.replicaCount` | 後端副本數 | `1` |
| `backend.springProfilesActive` | Spring profile | `dev` |
| `backend.storageType` | 檔案儲存：`local`、`s3`、`minio`、`oss` | `local` |
| `aiService.replicaCount` | AI 服務副本數 | `1` |
| `aiService.llmEmbeddingDimension` | 嵌入向量維度 | `1536` |
| `aiWorker.enabled` | 部署後台 AI worker | `true` |
| `aiWorker.replicaCount` | AI worker 副本數 | `1` |
| `postgres.enabled` | 部署 PostgreSQL StatefulSet | `true` |
| `rabbitmq.enabled` | 部署 RabbitMQ StatefulSet | `true` |
| `redis.enabled` | 部署 Redis StatefulSet | `true` |
| `minio.enabled` | 在 embedded 模式部署 MinIO 模型製品儲存 | `true` |

### 完整 Values 參考

所有可配置項見 [`values.yaml`](../../../../../../deployment/k8s/helm/jobcopilot/values.yaml)。

---

## Secret 管理

### 方案 1：Helm 管理 Secret（僅開發）

直接在 values 中設定密鑰：

```yaml
secrets:
  jwtSecret: "your-secret"
  postgresPassword: "your-password"
```

### 方案 2：預先建立 Secret（生產建議）

```bash
# 手動建立 Secret
kubectl create secret generic jobcopilot-secrets \
  --namespace=jobcopilot \
  --from-literal=JWT_SECRET=... \
  --from-literal=ADMIN_EMAIL=admin@example.com \
  --from-literal=ADMIN_PASSWORD=your-admin-password \
  --from-literal=POSTGRES_PASSWORD=... \
  --from-literal=SPRING_DATASOURCE_USERNAME=resume_user \
  --from-literal=SPRING_DATASOURCE_PASSWORD=... \
  --from-literal=RABBITMQ_USERNAME=... \
  --from-literal=SPRING_RABBITMQ_USERNAME=... \
  --from-literal=SPRING_RABBITMQ_PASSWORD=... \
  --from-literal=RABBITMQ_DEFAULT_USER=... \
  --from-literal=RABBITMQ_DEFAULT_PASS=... \
  --from-literal=RABBITMQ_PASSWORD=... \
  --from-literal=REDIS_PASSWORD=... \
  --from-literal=MINIO_ACCESS_KEY=... \
  --from-literal=MINIO_SECRET_KEY=... \
  --from-literal=INTERNAL_API_KEY=...

# 在安裝時引用
helm install jobcopilot . \
  --set secrets.existingSecret=jobcopilot-secrets
```

方式二中指向同一帳號的鍵必須一致：`RABBITMQ_PASSWORD`、`SPRING_RABBITMQ_PASSWORD`、`RABBITMQ_DEFAULT_PASS` 使用同一個密碼，`RABBITMQ_USERNAME`、`SPRING_RABBITMQ_USERNAME`、`RABBITMQ_DEFAULT_USER` 使用同一個使用者名稱，`SPRING_DATASOURCE_PASSWORD` 同樣要等於 `POSTGRES_PASSWORD`。

### 方案 3：External Secrets Operator

```yaml
secrets:
  existingSecret: "jobcopilot-eso-secret"
```

可配置 ESO 從 AWS Secrets Manager、Azure Key Vault 或 GCP Secret Manager 同步密鑰。

---

## PostgreSQL 初始化

當 `global.infraMode=embedded` 時，chart 會把 `init.sql` 和 `init-db.sh` 掛載到 PostgreSQL Pod。初始化腳本會：

1. 建立所有表（users、resumes、jobs、conversations 等）
2. 啟用 `pgvector` 擴充套件
3. 將 `vector(1536)` 替換為配置的維度
4. 在維度 <= 2000 時建立 HNSW 索引

提供 `init.sql`：

```bash
helm install jobcopilot . \
  --set-file postgres.initSql=../../../backend/app/src/main/resources/db/init.sql
```

生產環境使用 `managed` 模式時，Flyway 會自動處理遷移。

---

## GCP Vertex AI 憑據

掛載 GCP 服務帳號密鑰：

```bash
# Base64 編碼密鑰檔案
export GCP_CREDS_B64=$(base64 -w 0 /path/to/gcp-service-account.json)

helm install jobcopilot . \
  --set secrets.gcpCredentialsJson="$GCP_CREDS_B64"
```

chart 會建立獨立 Secret，並以唯讀卷掛載到 `/app/credentials/gcp-service-account.json`。

---

## 驗證 Chart

```bash
# Lint
helm lint . --set secrets.adminEmail=you@example.com --set secrets.adminPassword=change-me

# 只渲染模板，不安裝
helm template jobcopilot . \
  --set secrets.adminEmail=you@example.com --set secrets.adminPassword=change-me \
  -f values.yaml \
  -f values-production.yaml > rendered.yaml

# 使用驗證腳本
../../scripts/validate-manifests.sh
```

---

## 自訂映像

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

生產高可用建議：

1. 使用**託管中介軟體**（`global.infraMode=managed`）：RDS/Cloud SQL、Amazon MQ/MemoryStore
2. 啟用 **HPA**（`backend.autoscaling.enabled=true`、`aiService.autoscaling.enabled=true`）
3. 啟用 **PDB**（`pdb.enabled=true`）
4. 為所有無狀態服務執行多個副本
5. 使用 anti-affinity 規則把 Pod 分散到不同節點（必要時加入 values）

該 chart 不會在 Kubernetes 內建構 PostgreSQL/RabbitMQ/Redis 高可用叢集。
如需內建高可用，可考慮：

- PostgreSQL: [CloudNativePG](https://cloudnative-pg.io/)
- RabbitMQ: [RabbitMQ Cluster Operator](https://www.rabbitmq.com/kubernetes/operator/operator-overview)
- Redis: [Redis Operator](https://github.com/OT-CONTAINER-KIT/redis-operator)

## 從舊版 chart 升級

舊版 chart 把 PostgreSQL 資料留在容器的暫時儲存上，而不是 PVC 上。任何 Pod 重建（包括本次升級）都會丟棄資料，因此必須在升級前匯出。

```bash
# 以下名稱假設 release 為 `jobcopilot`、命名空間為 `jobcopilot`，請依實際情況調整。使用 Argo CD 時先關閉自動同步。
# 1. 停止所有寫入資料庫的工作負載。
kubectl -n jobcopilot scale deploy jobcopilot-backend jobcopilot-ai-service jobcopilot-ai-worker --replicas=0
# 2. 從舊 Pod 匯出資料庫。
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- pg_dump -U resume_user -Fc resume_assistant > backup.dump
# 3. 升級。Helm 會恢復副本數，因此需要再次停寫。
helm upgrade jobcopilot . -n jobcopilot -f <your-values.yaml>
kubectl -n jobcopilot scale deploy jobcopilot-backend jobcopilot-ai-service jobcopilot-ai-worker --replicas=0
kubectl -n jobcopilot rollout status statefulset/jobcopilot-postgres
# 4. 還原到空庫：新磁碟區已寫入過種子資料。
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- dropdb -U resume_user --force resume_assistant
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- createdb -U resume_user resume_assistant
kubectl -n jobcopilot exec -i jobcopilot-postgres-0 -c postgresql -- pg_restore -U resume_user -d resume_assistant --exit-on-error < backup.dump
# 5. 再次執行同一條 `helm upgrade` 恢復副本數，然後重新開啟 Argo CD 自動同步。
```
