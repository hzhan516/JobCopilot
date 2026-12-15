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

自动方式见 [`scripts/deploy.py`](../../one-file-deploy.md)。也可以用同一份变量文件手工创建 Secret：

```bash
# 在仓库根目录执行。<variable-file> 为不加引号的 KEY=VALUE 行。
(umask 077; grep -E '^(ADMIN_EMAIL|ADMIN_PASSWORD|JWT_SECRET|INTERNAL_API_KEY|POSTGRES_DB|POSTGRES_USER|POSTGRES_PASSWORD|RABBITMQ_USERNAME|RABBITMQ_PASSWORD|REDIS_PASSWORD|MINIO_ACCESS_KEY|MINIO_SECRET_KEY|LLM_TEXT_MODEL|GEMINI_API_KEY|OPENAI_API_KEY|OPENAI_API_BASE|ANTHROPIC_API_KEY)=' <variable-file> > secret.env)
kubectl create secret generic jobcopilot-secrets --namespace=jobcopilot --from-env-file=secret.env
rm secret.env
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

`kubectl apply` 看不到运行中 Pod 里的文件。若后端把上传文件存放在 Pod 磁盘上（本版本之前的发布），请[先迁移](../../upload-migration.md)，否则应用时会销毁它们。

各 overlay 仅以命名空间区分环境，保持 base 的资源名称。此前版本给 production 资源加了 `prod-` 前缀；应用新 overlay 会在旁边另建一套资源，不会接管旧数据卷。两套资源的标签相同，新的 Service 会把流量同时分给旧数据存储和空的新数据存储。**应用之前**请先备份数据，并把所有 `prod-` Deployment 和 StatefulSet 缩容到 0；迁移后的数据核对无误前保留其数据卷（见数据卷升级章节）。

网络策略只放行 `traefik` 命名空间中带 `app.kubernetes.io/name: traefik` 标签的 Pod，`kube-system` 中的 `traefik`（k3s），或 `ingress-nginx` 命名空间中的 `ingress-nginx`。如果控制器部署在别处，请修改 `networkPolicy.ingressControllers`（Helm）或 `base/network-policies.yaml` 中的来源条目。

development overlay 部署到 `jobcopilot-kustomize` 命名空间，访问域名为 `kustomize.jobcopilot.local`；请在该命名空间创建 Secret 和 ConfigMap。

不要添加 `namePrefix`：应用 ConfigMap 与 Nginx 配置内嵌了短服务名，Kustomize 不会改写它们。

### 升级已有数据卷

`dev` profile 不执行迁移，PostgreSQL 初始化脚本也只在空数据卷上运行。发布新版 backend 之前，请在仓库根目录补建新增的表（可重复执行）；这些表不存在时 backend 会一直处于 NotReady。请按你的 release 或 overlay 调整命名空间和 Pod 名。请先创建第 2 步中的 `jobcopilot-postgres-init` ConfigMap。

```bash
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl exec -i -n jobcopilot jobcopilot-postgres-0 -- \
    sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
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
