# Kubernetes 部署指南

> [English](../../../../deployment/k8s/README.md) | [簡體中文](../../../zh-Hans-CN/deployment/k8s/README.md) | [繁體中文](README.md)

## 概述

本目錄為 JobCopilot 平台提供**生產級** Kubernetes 部署配置。

### 三種部署方式

| 方式 | 適用場景 | 檔案位置 |
|------|----------|----------|
| **Helm Chart** | 生產環境、多環境、版本化發佈 | [`helm/jobcopilot/`](../../../../deployment/k8s/helm/jobcopilot/) |
| **ArgoCD GitOps** | 使用 GitOps 工作流的團隊、審計追蹤 | [`argocd/`](../../../../deployment/k8s/argocd/) |
| **原生 YAML + Kustomize** | 快速測試、學習、無 Helm 的 CI | [`plain-yaml/`](../../../../deployment/k8s/plain-yaml/) |

### 兩種基礎設施模式

| 模式 | 說明 | 適用時機 |
|------|------|----------|
| **自建 (Embedded)** | PostgreSQL + RabbitMQ + Redis + MinIO 以 StatefulSet 執行在 K8s 內 | 開發、測試、小型叢集 |
| **託管 (Managed)** | 使用雲廠商託管資料庫 / 訊息佇列 / 快取 (RDS, CloudAMQP, ElastiCache) | **生產環境推薦** |

透過 Helm values 切換模式：`global.infraMode`（`embedded` 或 `managed`）。

---

## 前置條件

- **Kubernetes** 1.28+ 叢集（託管或自建）
- 已配置叢集存取的 **kubectl**
- **Helm** 3.14+（用於 Helm 部署）
- **Ingress Controller**（nginx-ingress、Traefik、AWS ALB 等）
- **cert-manager**（可選，用於自動 TLS）
- **StorageClass**（用於自建模式的資料庫 PVC）

---

## 快速開始

### 1. 準備金鑰

自動方式見 [`scripts/deploy.py`](../one-file-deploy.md)。也可以用同一份變數檔手動建立 Secret：

```bash
kubectl create namespace jobcopilot
```

```bash
# 在儲存庫根目錄執行。<variable-file> 為不加引號的 KEY=VALUE 行。
(umask 077; grep -E '^(ADMIN_EMAIL|ADMIN_PASSWORD|JWT_SECRET|INTERNAL_API_KEY|POSTGRES_DB|POSTGRES_USER|POSTGRES_PASSWORD|RABBITMQ_USERNAME|RABBITMQ_PASSWORD|REDIS_PASSWORD|MINIO_ACCESS_KEY|MINIO_SECRET_KEY|LLM_TEXT_MODEL|GEMINI_API_KEY|OPENAI_API_KEY|OPENAI_API_BASE|ANTHROPIC_API_KEY)=' <variable-file> > secret.env)
kubectl create secret generic jobcopilot-secrets --namespace=jobcopilot --from-env-file=secret.env
rm secret.env
```

### 2. 使用 Helm 部署（推薦）

任何憑證都沒有預設值。請先建立 Secret（見下文方式 2），或使用 [`scripts/deploy.py`](../one-file-deploy.md) 一步完成。之後的安裝指令需帶 `--set namespace.create=false --set secrets.existingSecret=jobcopilot-secrets`。

```bash
# 自建模式（開發）
helm install jobcopilot ./helm/jobcopilot \
  --namespace jobcopilot \
  --create-namespace \
  -f ./helm/jobcopilot/values.yaml \
  -f ./helm/jobcopilot/values-minimal.yaml

# 託管模式（生產）
helm install jobcopilot ./helm/jobcopilot \
  --namespace jobcopilot \
  --create-namespace \
  -f ./helm/jobcopilot/values.yaml \
  -f ./helm/jobcopilot/values-production.yaml
```

### 3. 驗證

```bash
kubectl get pods -n jobcopilot
kubectl get ingress -n jobcopilot

# 檢查後端健康
kubectl port-forward svc/jobcopilot-backend 8080:8080 -n jobcopilot
curl http://localhost:8080/api/actuator/health

# 檢查 AI 服務健康
kubectl port-forward svc/jobcopilot-ai-service 8000:8000 -n jobcopilot
curl http://localhost:8000/health
```

---

## 架構

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                              Ingress Controller                              │
│                         (TLS 終止、路徑路由)                                  │
└─────────────────────────────┬───────────────────────────────────────────────┘
                              │
              ┌───────────────┴───────────────┐
              │                               │
        /api/*                             /* (SPA)
              │                               │
    ┌─────────▼─────────┐          ┌─────────▼─────────┐
    │     後端 (Backend) │          │     前端 (Frontend)│
    │  (Spring Boot)    │          │  (React + Nginx)  │
    │   replicas: 3     │          │   replicas: 3     │
    └─────────┬─────────┘          └───────────────────┘
              │
    ┌─────────┼─────────┐
    │         │         │
    ▼         ▼         ▼
┌───────┐ ┌───────┐ ┌─────────────┐
│PostgreSQL│ │RabbitMQ│ │    Redis     │
│(Stateful)│ │(Stateful)│ │  (Stateful)  │
└───────┘ └───────┘ └─────────────┘
    │         │         │
    │    ┌────┘         │
    │    │              │
    ▼    ▼              ▼
┌─────────────────────────────────────┐
│           AI 服務 (AI Service)       │
│        (Python FastAPI)              │
│         replicas: 3                  │
└─────────────────────────────────────┘
```

### 網路隔離

三層 NetworkPolicy 隔離：
- **第一層**: Ingress -> 僅前端
- **第二層**: 後端 <-> AI 服務 / AI Worker <-> RabbitMQ <-> Redis / MinIO
- **第三層**: 後端 -> 僅 PostgreSQL

外部 LLM 呼叫：AI 服務與 AI Worker **預設放行任意目的地的 TCP 443 出站**，否則預設拒絕出站策略會攔截所有模型供應商請求。可自訂：Helm `networkPolicy.llmEgress.ports` / `networkPolicy.llmEgress.cidrs`（`ports` 為空則關閉），或編輯 `plain-yaml/base/network-policies.yaml` 中的 443 規則（用 `ipBlock` 收窄、改連接埠或刪除）。

---

## 儲存建議

### 檔案儲存（後端 <-> AI 服務共享檔案）

Docker Compose 使用共享卷。在 K8s 中，**生產環境不要使用 ReadWriteMany PVC**。

| 選項 | 配置 | 推薦度 |
|--------|-------|----------------|
| **S3 / 相容 S3** | `STORAGE_TYPE=s3` | **生產環境推薦** |
| **MinIO** | `STORAGE_TYPE=minio` | 私有雲 / 內網 |
| **阿里雲 OSS** | `STORAGE_TYPE=oss` | 阿里雲環境 |
| **ReadWriteMany PVC** | `STORAGE_TYPE=local` | 最後手段；需要 NFS/CephFS CSI |

---

## 目錄結構

```
k8s/
├── README.md                          # 本檔案
├── helm/
│   └── jobcopilot/
│       ├── Chart.yaml
│       ├── values.yaml                # 預設值（自建、開發）
│       ├── values-production.yaml     # 生產覆蓋（託管中介軟體）
│       ├── values-minimal.yaml        # 最小資源（kind/minikube）
│       └── templates/                 # 所有 K8s 資源
├── argocd/
│   ├── app-of-apps/
│   │   └── jobcopilot-root.yaml
│   └── applications/
│       ├── jobcopilot-dev.yaml
│       ├── jobcopilot-staging.yaml
│       └── jobcopilot-prod.yaml
├── plain-yaml/
│   ├── base/                          # Kustomize 基礎資源
│   │   ├── namespace.yaml
│   │   ├── configmap.yaml
│   │   ├── kustomization.yaml
│   │   ├── network-policies.yaml
│   │   ├── ingress.yaml
│   │   ├── postgres/
│   │   ├── rabbitmq/
│   │   ├── redis/
│   │   ├── minio/
│   │   ├── backend/
│   │   ├── ai-service/
│   │   ├── ai-worker/
│   │   └── frontend/
│   └── overlays/
│       ├── development/
│       └── production/
└── scripts/
    ├── generate-secrets.sh
    └── validate-manifests.sh
```

---

## 故障排除

### Pod 卡在 Pending

```bash
# 檢查 PVC 綁定
kubectl get pvc -n jobcopilot
kubectl describe pvc <name> -n jobcopilot

# 確保 StorageClass 存在
kubectl get storageclass
```

### 後端無法連線 PostgreSQL

```bash
# 驗證 NetworkPolicy 允許後端存取 PostgreSQL
kubectl get networkpolicies -n jobcopilot

# 檢查 Pod 內 DNS 解析
kubectl exec -it deploy/jobcopilot-backend -n jobcopilot -- nslookup jobcopilot-postgres
```

### Ingress 不工作

```bash
# 驗證 Ingress Controller 已安裝
kubectl get pods -n ingress-nginx

# 檢查 Ingress 事件
kubectl describe ingress jobcopilot -n jobcopilot
```

---

## 安全加固

- 所有容器以 **非 root** 使用者執行
- 盡可能啟用 **readOnlyRootFilesystem**
- **NetworkPolicies** 強制三層隔離
- 透過 **existingSecret** 或 **External Secrets Operator** 管理金鑰
- **PodDisruptionBudgets** 防止自願中斷
- **Resource quotas** 防止 noisy-neighbor 問題

---

## 貢獻

新增環境變數時：
1. 將非敏感變數加入 `templates/configmap.yaml`
2. 將敏感變數加入 `templates/secrets.yaml` 和 `scripts/generate-secrets.sh`
3. 在 `values.yaml` 中設定預設值
4. 在本 README 中補充文件

---

## 授權條款

與主專案一致。參見 [../../../LICENSE](../../../../../LICENSE)。
