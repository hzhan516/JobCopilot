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

自動方式見 [`scripts/deploy.py`](../../one-file-deploy.md)。也可以用同一份變數檔手動建立 Secret：

```bash
# 在儲存庫根目錄執行。<variable-file> 為不加引號的 KEY=VALUE 行。
(umask 077; grep -E '^(ADMIN_EMAIL|ADMIN_PASSWORD|JWT_SECRET|INTERNAL_API_KEY|POSTGRES_DB|POSTGRES_USER|POSTGRES_PASSWORD|RABBITMQ_USERNAME|RABBITMQ_PASSWORD|REDIS_PASSWORD|MINIO_ACCESS_KEY|MINIO_SECRET_KEY|LLM_TEXT_MODEL|GEMINI_API_KEY|OPENAI_API_KEY|OPENAI_API_BASE|ANTHROPIC_API_KEY)=' <variable-file> > secret.env)
kubectl create secret generic jobcopilot-secrets --namespace=jobcopilot --from-env-file=secret.env
rm secret.env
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

`kubectl apply` 看不到執行中 Pod 裡的檔案。若後端把上傳檔案存放在 Pod 磁碟上（本版本之前的發行版），請[先遷移](../../upload-migration.md)，否則套用時會銷毀它們。

各 overlay 僅以命名空間區分環境，保留 base 的資源名稱。先前版本為 production 資源加上 `prod-` 前綴；套用新 overlay 會在旁邊另建一套資源，不會接管舊資料卷。兩套資源的標籤相同，新的 Service 會把流量同時分給舊資料儲存與空的新資料儲存。**套用之前**請先備份資料，並將所有 `prod-` Deployment 與 StatefulSet 縮容到 0；遷移後的資料核對無誤前保留其資料卷（見資料卷升級章節）。

網路政策只放行 `traefik` 命名空間中帶有 `app.kubernetes.io/name: traefik` 標籤的 Pod，`kube-system` 中的 `traefik`（k3s），或 `ingress-nginx` 命名空間中的 `ingress-nginx`。若控制器部署在別處，請修改 `networkPolicy.ingressControllers`（Helm）或 `base/network-policies.yaml` 中的來源項目。

development overlay 部署到 `jobcopilot-kustomize` 命名空間，存取網域為 `kustomize.jobcopilot.local`；請在該命名空間建立 Secret 和 ConfigMap。

請勿加入 `namePrefix`：應用程式 ConfigMap 與 Nginx 設定內嵌了短服務名稱，Kustomize 不會改寫它們。

### 升級既有資料卷

`dev` profile 不執行遷移，PostgreSQL 初始化腳本也只在空的資料卷上執行。部署新版 backend 之前，請在儲存庫根目錄補建新增的資料表（可重複執行）；這些資料表不存在時 backend 會一直處於 NotReady。請依你的 release 或 overlay 調整命名空間和 Pod 名稱。請先建立第 2 步中的 `jobcopilot-postgres-init` ConfigMap。

```bash
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl exec -i -n jobcopilot jobcopilot-postgres-0 -- \
    sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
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
