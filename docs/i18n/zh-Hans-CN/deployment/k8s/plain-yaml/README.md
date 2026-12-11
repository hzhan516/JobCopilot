# 原生 YAML + Kustomize 部署

> [English](../../../../../deployment/k8s/plain-yaml/README.md) | [简体中文](README.md) | [繁體中文](../../../../zh-Hant-TW/deployment/k8s/plain-yaml/README.md)

## 概述

本目录为不使用 Helm 的环境提供原始 Kubernetes YAML 清单及 Kustomize overlay。

## 目录结构

```
plain-yaml/
├── kustomization.yaml          # 包装 base/ 的默认命名空间
├── base/                       # 基础资源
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

## 快速开始

请先创建命名空间；下面的 Secret 和 ConfigMap 都位于其中。

```bash
kubectl create namespace jobcopilot
```

### 1. 创建密钥

```bash
# 从 .env 生成
../scripts/generate-secrets.sh .env jobcopilot | kubectl apply -f -

# 或手动创建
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

### 2. 创建数据库初始化 ConfigMap

PostgreSQL 使用该 ConfigMap 初始化空数据卷。请在仓库根目录执行，并使用实际部署的命名空间。

```bash
kubectl create configmap jobcopilot-postgres-init \
  --namespace=jobcopilot \
  --from-file=init-db.sh=backend/app/src/main/resources/db/init-db.sh \
  --from-file=init.sql=backend/app/src/main/resources/db/init.sql
```

### 3. 部署基础层

```bash
# 应用所有基础资源
kubectl apply -k .
```

### 4. 使用 Overlay 部署

```bash
# 开发环境
kubectl apply -k overlays/development/

# 生产环境
kubectl apply -k overlays/production/
```

development overlay 部署到 `jobcopilot-kustomize` 命名空间，访问域名为 `kustomize.jobcopilot.local`；请在该命名空间创建 Secret 和 ConfigMap。

不要添加 `namePrefix`：应用 ConfigMap 与 Nginx 配置内嵌了短服务名，Kustomize 不会改写它们。

### 升级已有数据卷

`dev` profile 不执行迁移，PostgreSQL 初始化脚本也只在空数据卷上运行。发布新版 backend 之前，请在仓库根目录补建新增的表（可重复执行）；这些表不存在时 backend 会一直处于 NotReady。请按你的 release 或 overlay 调整命名空间和 Pod 名。请先创建第 2 步中的 `jobcopilot-postgres-init` ConfigMap。

```bash
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl exec -i -n jobcopilot jobcopilot-postgres-0 -- \
    psql -v ON_ERROR_STOP=1 -U resume_user -d resume_assistant \
    < "backend/app/src/main/resources/db/migration/$f"
done
```

## 自定义

### 修改基础资源

直接编辑 `base/` 下的文件。所有 overlay 继承自基础层。

### 创建新 Overlay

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

### 添加资源限制

在 overlay 中添加补丁：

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

### 排除自建中间件

使用托管中间件模式时，从 kustomization 中移除 StatefulSet 资源：

```yaml
resources:
  - namespace.yaml
  - configmap.yaml
  # ... 其他资源 ...
  # 不要包含 postgres/、rabbitmq/、redis/、minio/ 的 StatefulSet
```

## 不使用 Kustomize

你也可以直接逐个应用文件：

```bash
kubectl apply -f base/namespace.yaml
kubectl apply -f base/configmap.yaml
# ... 按顺序应用每个文件 ...
```

推荐顺序：
1. Namespace、ConfigMap、Secret
2. NetworkPolicies
3. PostgreSQL、RabbitMQ、Redis、MinIO（StatefulSets + Services）
4. Backend、AI Service、AI Worker、Frontend（Deployments + Services）
5. Ingress

## 验证

```bash
# 试运行
kubectl apply -k . --dry-run=client

# 服务端验证
kubectl apply -k . --dry-run=server
```
