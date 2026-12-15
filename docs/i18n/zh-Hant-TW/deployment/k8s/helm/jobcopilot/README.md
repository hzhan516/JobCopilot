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

任何憑證都沒有預設值。請先建立 Secret（見下文方式 2），或使用 [`scripts/deploy.py`](../../../one-file-deploy.md) 一步完成。之後的安裝指令需帶 `--set namespace.create=false --set secrets.existingSecret=jobcopilot-secrets`。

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

若執行中的後端把上傳檔案存放在 Pod 磁碟上（本版本之前的發行版），請[先遷移](../../../upload-migration.md)：`helm upgrade` 無法察覺，會直接銷毀這些檔案。[`scripts/deploy.py`](../../../one-file-deploy.md) 會在修改任何內容之前檢查。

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
| `backend.storageType` | 檔案儲存；Kubernetes 僅支援 `minio` | `minio` |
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

網路政策只放行 `traefik` 命名空間中帶有 `app.kubernetes.io/name: traefik` 標籤的 Pod，或 `ingress-nginx` 命名空間中的 `ingress-nginx`。若控制器部署在別處（k3s 的 Traefik 位於 `kube-system`），請修改 `networkPolicy.ingressControllers`（Helm）或 `base/network-policies.yaml` 中的兩個來源項目。

## Secret 管理

### 方案 1：Helm 管理 Secret（僅開發）

直接在 values 中設定密鑰：

```yaml
secrets:
  jwtSecret: "your-secret"
  postgresPassword: "your-password"
```

必須提供全部憑證（`jwtSecret`、`internalApiKey`、`postgresPassword`、`rabbitmqPassword`、`redisPassword`、`storage.minioAccessKey`、`storage.minioSecretKey`、`adminEmail`、`adminPassword`），否則 `helm template` 失敗。這樣設定的值會保存在 Helm release 中，只適合一次性環境。

### 方案 2：預先建立 Secret（生產建議）

自動方式見 [`scripts/deploy.py`](../../../one-file-deploy.md)。也可以用同一份變數檔手動建立 Secret：

```bash
kubectl create namespace jobcopilot
```

```bash
# 在儲存庫根目錄執行。<variable-file> 為不加引號的 KEY=VALUE 行。
(umask 077; grep -E '^(ADMIN_EMAIL|ADMIN_PASSWORD|JWT_SECRET|INTERNAL_API_KEY|POSTGRES_DB|POSTGRES_USER|POSTGRES_PASSWORD|RABBITMQ_USERNAME|RABBITMQ_PASSWORD|REDIS_PASSWORD|MINIO_ACCESS_KEY|MINIO_SECRET_KEY|LLM_TEXT_MODEL|GEMINI_API_KEY|OPENAI_API_KEY|OPENAI_API_BASE|ANTHROPIC_API_KEY)=' <variable-file> > secret.env)
kubectl create secret generic jobcopilot-secrets --namespace=jobcopilot --from-env-file=secret.env
rm secret.env
```

```bash
helm install jobcopilot ./docs/deployment/k8s/helm/jobcopilot --namespace jobcopilot \
  --set namespace.create=false --set secrets.existingSecret=jobcopilot-secrets \
  --set-file postgres.initSql=backend/app/src/main/resources/db/init.sql
```

Chart 將資源放在 `namespace.name`（預設 `jobcopilot`），而不是 Release 的 `--namespace`。若要使用其他命名空間，請在三條指令中一併替換，並額外傳入 `--set namespace.name=<命名空間>`。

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
helm lint . --set secrets.existingSecret=jobcopilot-secrets

# 只渲染模板，不安裝
helm template jobcopilot . \
  --set secrets.existingSecret=jobcopilot-secrets \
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
# 備份裡是舊資料表結構。補上缺少的資料表，否則新後端一直無法 Ready。
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl -n jobcopilot exec -i jobcopilot-postgres-0 -c postgresql -- psql -v ON_ERROR_STOP=1 -U resume_user -d resume_assistant \
    < "$(git rev-parse --show-toplevel)/backend/app/src/main/resources/db/migration/$f"
done
# 5. 再次執行同一條 `helm upgrade` 恢復副本數，然後重新開啟 Argo CD 自動同步。
```
