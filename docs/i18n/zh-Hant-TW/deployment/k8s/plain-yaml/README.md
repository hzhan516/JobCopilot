# 原生 YAML + Kustomize 部署

> [English](../../../../../deployment/k8s/plain-yaml/README.md) | [簡體中文](../../../../zh-Hans-CN/deployment/k8s/plain-yaml/README.md) | [繁體中文](README.md)

## 概述

本目錄為不使用 Helm 的環境提供原始 Kubernetes YAML 清單及 Kustomize overlay。

## 目錄結構

```
plain-yaml/
├── kustomization.yaml          # 包裝 base/ 的預設命名空間
├── base/                       # 基礎資源
│   ├── namespace.yaml
│   ├── configmap.yaml
│   ├── secrets-placeholder.yaml
│   ├── network-policies.yaml
│   ├── ingress.yaml
│   ├── postgres/
│   ├── rabbitmq/
│   ├── redis/
│   ├── minio/
│   ├── backend/
│   ├── ai-service/
│   ├── ai-worker/
│   └── frontend/
└── overlays/
    ├── development/
    └── production/
```

## 快速開始

請先建立命名空間；下面的 Secret 和 ConfigMap 都位於其中。

```bash
kubectl create namespace jobcopilot
```

### 1. 建立金鑰

```bash
# 從 .env 生成
../scripts/generate-secrets.sh .env jobcopilot | kubectl apply -f -

# 或手動建立
kubectl create secret generic jobcopilot-secrets \
  --namespace=jobcopilot \
  --from-literal=JWT_SECRET=your-secret \
  --from-literal=ADMIN_EMAIL=admin@example.com \
  --from-literal=ADMIN_PASSWORD=your-admin-password \
  --from-literal=POSTGRES_PASSWORD=your-password \
  --from-literal=RABBITMQ_PASSWORD=guest \
  --from-literal=SPRING_DATASOURCE_USERNAME=resume_user \
  --from-literal=SPRING_DATASOURCE_PASSWORD=your-password \
  --from-literal=RABBITMQ_USERNAME=guest \
  --from-literal=SPRING_RABBITMQ_USERNAME=guest \
  --from-literal=SPRING_RABBITMQ_PASSWORD=guest \
  --from-literal=REDIS_PASSWORD=your-redis-password \
  --from-literal=MINIO_ACCESS_KEY=your-minio-access-key \
  --from-literal=MINIO_SECRET_KEY=your-minio-secret-key \
  --from-literal=INTERNAL_API_KEY=your-internal-api-key
```

### 2. 建立資料庫初始化 ConfigMap

PostgreSQL 使用此 ConfigMap 初始化空的資料卷。請在儲存庫根目錄執行，並使用實際部署的命名空間。

```bash
kubectl create configmap jobcopilot-postgres-init \
  --namespace=jobcopilot \
  --from-file=init-db.sh=backend/app/src/main/resources/db/init-db.sh \
  --from-file=init.sql=backend/app/src/main/resources/db/init.sql
```

### 3. 部署基礎層

```bash
# 應用所有基礎資源
kubectl apply -k .
```

### 4. 使用 Overlay 部署

```bash
# 開發環境
kubectl apply -k overlays/development/

# 生產環境
kubectl apply -k overlays/production/
```

development overlay 部署到 `jobcopilot-kustomize` 命名空間，存取網域為 `kustomize.jobcopilot.local`；請在該命名空間建立 Secret 和 ConfigMap。

請勿加入 `namePrefix`：應用程式 ConfigMap 與 Nginx 設定內嵌了短服務名稱，Kustomize 不會改寫它們。

### 升級既有資料卷

`dev` profile 不執行遷移，PostgreSQL 初始化腳本也只在空的資料卷上執行。部署新版 backend 之前，請在儲存庫根目錄補建新增的資料表（可重複執行）；這些資料表不存在時 backend 會一直處於 NotReady。請依你的 release 或 overlay 調整命名空間和 Pod 名稱。請先建立第 2 步中的 `jobcopilot-postgres-init` ConfigMap。

```bash
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl exec -i -n jobcopilot jobcopilot-postgres-0 -- \
    psql -v ON_ERROR_STOP=1 -U resume_user -d resume_assistant \
    < "backend/app/src/main/resources/db/migration/$f"
done
```

## 自訂

### 修改基礎資源

直接編輯 `base/` 下的檔案。所有 overlay 繼承自基礎層。

### 建立新 Overlay

```bash
mkdir overlays/my-env
cat > overlays/my-env/kustomization.yaml <<EOF
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization

namespace: jobcopilot-my-env

resources:
  - ../../base

commonLabels:
  environment: my-env

patches:
  - target:
      kind: Ingress
      name: jobcopilot
    patch: |
      - op: replace
        path: /spec/rules/0/host
        value: my-env.jobcopilot.example.com
EOF
```

### 新增資源限制

在 overlay 中新增補丁：

```yaml
patches:
  - target:
      kind: Deployment
      name: jobcopilot-backend
    patch: |
      - op: add
        path: /spec/template/spec/containers/0/resources
        value:
          requests:
            memory: "1Gi"
            cpu: "500m"
          limits:
            memory: "2Gi"
            cpu: "2000m"
```

### 排除自建中介軟體

使用託管中介軟體模式時，從 kustomization 中移除 StatefulSet 資源：

```yaml
resources:
  - namespace.yaml
  - configmap.yaml
  # ... 其他資源 ...
  # 不要包含 postgres/、rabbitmq/、redis/、minio/ 的 StatefulSet
```

## 不使用 Kustomize

你也可以直接逐個應用檔案：

```bash
kubectl apply -f base/namespace.yaml
kubectl apply -f base/configmap.yaml
# ... 按順序應用每個檔案 ...
```

推薦順序：
1. Namespace、ConfigMap、Secret
2. NetworkPolicies
3. PostgreSQL、RabbitMQ、Redis、MinIO（StatefulSets + Services）
4. Backend、AI Service、AI Worker、Frontend（Deployments + Services）
5. Ingress

## 驗證

```bash
# 試執行
kubectl apply -k . --dry-run=client

# 伺服端驗證
kubectl apply -k . --dry-run=server
```
