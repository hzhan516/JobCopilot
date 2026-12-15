# Plain YAML + Kustomize Deployment

> [English](README.md) | [简体中文](../../../i18n/zh-Hans-CN/deployment/k8s/plain-yaml/README.md) | [繁體中文](../../../i18n/zh-Hant-TW/deployment/k8s/plain-yaml/README.md)

## Overview

This directory provides raw Kubernetes YAML manifests with Kustomize overlays for environments that do not use Helm.

## Directory Structure

```
plain-yaml/
├── kustomization.yaml          # Default namespace wrapper around base/
├── base/                       # Base resources and their kustomization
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

## Quick Start

Create the namespace first; the Secret and ConfigMap below live in it.

```bash
kubectl create namespace jobcopilot
```

### 1. Create Secrets

The automated path is [`scripts/deploy.py`](../../one-file-deploy.md). To create the Secret by hand from the same variable file:

```bash
# From the repository root. <variable-file> holds unquoted KEY=VALUE lines.
(umask 077; grep -E '^(ADMIN_EMAIL|ADMIN_PASSWORD|JWT_SECRET|INTERNAL_API_KEY|POSTGRES_DB|POSTGRES_USER|POSTGRES_PASSWORD|RABBITMQ_USERNAME|RABBITMQ_PASSWORD|REDIS_PASSWORD|MINIO_ACCESS_KEY|MINIO_SECRET_KEY|LLM_TEXT_MODEL|GEMINI_API_KEY|OPENAI_API_KEY|OPENAI_API_BASE|ANTHROPIC_API_KEY)=' <variable-file> > secret.env)
kubectl create secret generic jobcopilot-secrets --namespace=jobcopilot --from-env-file=secret.env
rm secret.env
```

### 2. Create the database bootstrap ConfigMap

PostgreSQL initializes an empty volume from this ConfigMap. Run from the repository root, using the namespace you deploy to.

```bash
kubectl create configmap jobcopilot-postgres-init \
  --namespace=jobcopilot \
  --from-file=init-db.sh=backend/app/src/main/resources/db/init-db.sh \
  --from-file=init.sql=backend/app/src/main/resources/db/init.sql
```

### 3. Deploy Base

```bash
# Apply all base resources
kubectl apply -k .
```

### 4. Deploy with Overlay

```bash
# Development
kubectl apply -k overlays/development/

# Production
kubectl apply -k overlays/production/
```

`kubectl apply` cannot see files inside running pods. If the backend keeps uploads on its pod disk (releases before this one), [migrate them first](../../upload-migration.md) or applying will destroy them.

Overlays are separated by namespace only and keep the base resource names. Releases before this one prefixed production resources with `prod-`; applying the new overlay creates a second set next to them and does not adopt their data volumes. Both sets carry the same labels, so the new Services would balance traffic across the old and the empty new data stores. **Before applying**, back up the data and scale every `prod-` Deployment and StatefulSet to zero; keep their volumes until the migrated data is verified (see the volume upgrade section).

Network policies admit ingress traffic only from pods labelled `app.kubernetes.io/name: traefik` in the `traefik` namespace, `traefik` in `kube-system` (k3s), or `ingress-nginx` in `ingress-nginx`. If your controller runs elsewhere, change `networkPolicy.ingressControllers` (Helm) or the peers in `base/network-policies.yaml`.

The development overlay deploys to the `jobcopilot-kustomize` namespace with host `kustomize.jobcopilot.local`; create the Secret and ConfigMap there.

Do not add a `namePrefix`: the application ConfigMap and the Nginx configuration embed short Service names that Kustomize does not rewrite.

### Upgrading an existing data volume

The `dev` profile runs no migrations, and PostgreSQL init scripts run only on an empty volume. Before rolling out a newer backend, apply the added tables from the repository root (safe to run again). The backend stays NotReady until they exist. Adjust the namespace and Pod name to your release or overlay. Create the `jobcopilot-postgres-init` ConfigMap from step 2 first.

```bash
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl exec -i -n jobcopilot jobcopilot-postgres-0 -- \
    sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' \
    < "backend/app/src/main/resources/db/migration/$f"
done
```

## Customization

### Modifying Base Resources

Edit files under `base/` directly. All overlays inherit from base.

### Creating a New Overlay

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

### Adding Resource Limits

Add a patch to your overlay:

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

### Excluding Embedded Middleware

For managed middleware mode, remove StatefulSet resources from the kustomization:

```yaml
resources:
  - namespace.yaml
  - configmap.yaml
  # ... other resources ...
  # Do NOT include postgres/, rabbitmq/, redis/ StatefulSets
```

## Without Kustomize

You can apply individual files directly:

```bash
kubectl apply -f base/namespace.yaml
kubectl apply -f base/configmap.yaml
# ... apply each file in order ...
```

Recommended order:
1. Namespace, ConfigMap, Secret
2. NetworkPolicies
3. PostgreSQL, RabbitMQ, Redis (StatefulSets + Services)
4. Backend, AI Service, Frontend (Deployments + Services)
5. Ingress

## Validation

```bash
# Dry run
kubectl apply -k . --dry-run=client

# With server-side validation
kubectl apply -k . --dry-run=server
```
