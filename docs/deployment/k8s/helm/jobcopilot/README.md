# JobCopilot Helm Chart

> [English](README.md) | [简体中文](../../../../i18n/zh-Hans-CN/deployment/k8s/helm/jobcopilot/README.md) | [繁體中文](../../../../i18n/zh-Hant-TW/deployment/k8s/helm/jobcopilot/README.md)

## Overview

This Helm chart deploys the complete JobCopilot platform on Kubernetes.

## Installation

### Prerequisites

```bash
# Add bitnami repo if you need dependent charts (optional)
# helm repo add bitnami https://charts.bitnami.com/bitnami
# helm repo update
```

### Quick Install

No credential has a default. Create the Secret first (Option 2 below), or use [`scripts/deploy.py`](../../../one-file-deploy.md), which does both steps. The install commands then need `--set namespace.create=false --set secrets.existingSecret=jobcopilot-secrets`.

```bash
# Create namespace first
kubectl create namespace jobcopilot

# Install with defaults (embedded middleware, dev profile)
helm install jobcopilot . \
  --namespace jobcopilot

# Install for production (managed middleware)
helm install jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-production.yaml

# Install for minimal resources (kind/minikube)
helm install jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-minimal.yaml
```

### Upgrade

If the running backend keeps uploads on its pod disk (releases before this one), [migrate them first](../../../upload-migration.md): `helm upgrade` cannot detect this and would destroy them. [`scripts/deploy.py`](../../../one-file-deploy.md) checks before it changes anything.

```bash
helm upgrade jobcopilot . \
  --namespace jobcopilot \
  -f values.yaml \
  -f values-production.yaml
```

### Upgrading an existing data volume

The `dev` profile runs no migrations, and PostgreSQL init scripts run only on an empty volume. Before rolling out a newer backend, apply the added tables from the repository root (safe to run again). The backend stays NotReady until they exist. Adjust the namespace and Pod name to your release or overlay.

```bash
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl exec -i -n jobcopilot jobcopilot-postgres-0 -- \
    psql -v ON_ERROR_STOP=1 -U resume_user -d resume_assistant \
    < "backend/app/src/main/resources/db/migration/$f"
done
```

### Uninstall

```bash
helm uninstall jobcopilot --namespace jobcopilot
# Note: PVCs are NOT deleted by default to prevent data loss
kubectl delete pvc -n jobcopilot -l app.kubernetes.io/name=jobcopilot
```

---

## Configuration

### Key Parameters

| Parameter | Description | Default |
|-----------|-------------|---------|
| `global.infraMode` | Middleware mode: `embedded` or `managed` | `embedded` |
| `secrets.existingSecret` | Use pre-created Secret instead of Helm-managed | `""` |
| `ingress.host` | Ingress domain | `jobcopilot.local` |
| `ingress.tls.enabled` | Enable TLS | `false` |
| `ingress.className` | IngressClass of your controller (the `nginx.*` annotations only apply to ingress-nginx) | `traefik` |
| `networkPolicy.llmEgress.ports` | TCP ports the AI service and worker may reach on any host (external LLM providers); `[]` disables | `[443]` |
| `networkPolicy.llmEgress.cidrs` | Restrict that egress to these CIDRs | `[]` (any) |
| `backend.replicaCount` | Backend replicas | `1` |
| `backend.springProfilesActive` | Spring profile | `dev` |
| `backend.storageType` | File storage; only `minio` is supported in Kubernetes | `minio` |
| `aiService.replicaCount` | AI service replicas | `1` |
| `aiService.llmEmbeddingDimension` | Embedding vector dimension | `1536` |
| `aiWorker.enabled` | Deploy background AI worker | `true` |
| `aiWorker.replicaCount` | AI worker replicas | `1` |
| `postgres.enabled` | Deploy PostgreSQL StatefulSet | `true` |
| `rabbitmq.enabled` | Deploy RabbitMQ StatefulSet | `true` |
| `redis.enabled` | Deploy Redis StatefulSet | `true` |
| `minio.enabled` | Deploy MinIO model artifact storage in embedded mode | `true` |
| `minio.image.tag` | MinIO image tag used when `minio.image.digest` is empty; only the digest pins the image | `latest` |
| `minio.image.digest` | Optional MinIO image digest; when set, renders `repository@digest` instead of `repository:tag` | `sha256:3eca1c5c...` |

### Full Values Reference

See [`values.yaml`](./values.yaml) for all configurable options.

---

Network policies admit ingress traffic only from pods labelled `app.kubernetes.io/name: traefik` in the `traefik` namespace, or `ingress-nginx` in `ingress-nginx`. If your controller runs elsewhere (k3s ships Traefik in `kube-system`), change `networkPolicy.ingressControllers` (Helm) or the two peers in `base/network-policies.yaml`.

## Secret Management

### Option 1: Helm-managed Secret (dev only)

Set secrets directly in values:
```yaml
secrets:
  jwtSecret: "your-secret"
  postgresPassword: "your-password"
```

Every credential must be given (`jwtSecret`, `internalApiKey`, `postgresPassword`, `rabbitmqPassword`, `redisPassword`, `storage.minioAccessKey`, `storage.minioSecretKey`, `adminEmail`, `adminPassword`); `helm template` fails otherwise. Values set this way are stored in the Helm release, so use it for disposable environments only.

### Option 2: Pre-created Secret (production recommended)

The automated path is [`scripts/deploy.py`](../../../one-file-deploy.md). To create the Secret by hand from the same variable file:

```bash
kubectl create namespace jobcopilot
```

```bash
# From the repository root. <variable-file> holds unquoted KEY=VALUE lines.
(umask 077; grep -E '^(ADMIN_EMAIL|ADMIN_PASSWORD|JWT_SECRET|INTERNAL_API_KEY|POSTGRES_DB|POSTGRES_USER|POSTGRES_PASSWORD|RABBITMQ_USERNAME|RABBITMQ_PASSWORD|REDIS_PASSWORD|MINIO_ACCESS_KEY|MINIO_SECRET_KEY|LLM_TEXT_MODEL|GEMINI_API_KEY|OPENAI_API_KEY|OPENAI_API_BASE|ANTHROPIC_API_KEY)=' <variable-file> > secret.env)
kubectl create secret generic jobcopilot-secrets --namespace=jobcopilot --from-env-file=secret.env
rm secret.env
```

```bash
helm install jobcopilot ./docs/deployment/k8s/helm/jobcopilot --namespace jobcopilot \
  --set namespace.create=false --set secrets.existingSecret=jobcopilot-secrets \
  --set-file postgres.initSql=backend/app/src/main/resources/db/init.sql
```

The chart places its resources in `namespace.name` (default `jobcopilot`), not in the `--namespace` of the release. To use another namespace, change it in all three commands and also pass `--set namespace.name=<namespace>`.

### Option 3: External Secrets Operator

```yaml
secrets:
  existingSecret: "jobcopilot-eso-secret"
```

Configure ESO to sync from AWS Secrets Manager, Azure Key Vault, or GCP Secret Manager.

---

## PostgreSQL Initialization

When `global.infraMode=embedded`, the chart mounts `init.sql` and `init-db.sh` into the PostgreSQL pod. The init script:

1. Creates all tables (users, resumes, jobs, conversations, etc.)
2. Enables `pgvector` extension
3. Substitutes `vector(1536)` with the configured dimension
4. Creates HNSW index if dimension <= 2000

To provide `init.sql`:
```bash
helm install jobcopilot . \
  --set-file postgres.initSql=../../../backend/app/src/main/resources/db/init.sql
```

For production with `managed` mode, Flyway handles migrations automatically.

---

## GCP Vertex AI Credentials

To mount a GCP service account key:

```bash
# Base64-encode the key file
export GCP_CREDS_B64=$(base64 -w 0 /path/to/gcp-service-account.json)

helm install jobcopilot . \
  --set secrets.gcpCredentialsJson="$GCP_CREDS_B64"
```

The chart will create a separate Secret and mount it as a read-only volume at `/app/credentials/gcp-service-account.json`.

---

## Validating the Chart

```bash
# Lint
helm lint . --set secrets.existingSecret=jobcopilot-secrets

# Render templates without installing
helm template jobcopilot . \
  --set secrets.existingSecret=jobcopilot-secrets \
  -f values.yaml \
  -f values-production.yaml > rendered.yaml

# Use the validation script
../../scripts/validate-manifests.sh
```

---

## Customizing Images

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

## High Availability

For production HA:

1. Use **managed middleware** (`global.infraMode=managed`) -- RDS/Cloud SQL, Amazon MQ/MemoryStore
2. Enable **HPA** (`backend.autoscaling.enabled=true`, `aiService.autoscaling.enabled=true`)
3. Enable **PDB** (`pdb.enabled=true`)
4. Run **multiple replicas** for all stateless services
5. Use **anti-affinity** rules to spread pods across nodes (add to values if needed)

The chart does NOT build HA clusters for PostgreSQL/RabbitMQ/Redis inside K8s.
For embedded HA, consider:
- PostgreSQL: [CloudNativePG](https://cloudnative-pg.io/)
- RabbitMQ: [RabbitMQ Cluster Operator](https://www.rabbitmq.com/kubernetes/operator/operator-overview)
- Redis: [Redis Operator](https://github.com/OT-CONTAINER-KIT/redis-operator)

## Upgrading from an earlier chart

Earlier chart versions left the PostgreSQL data on the container's ephemeral storage, not on the PVC. Any pod recreation, including this upgrade, discards it, so take the dump before upgrading.

```bash
# The names assume release `jobcopilot` in namespace `jobcopilot`; adjust them to yours. With Argo CD, disable automated sync first.
# 1. Stop everything that writes to the database.
kubectl -n jobcopilot scale deploy jobcopilot-backend jobcopilot-ai-service jobcopilot-ai-worker --replicas=0
# 2. Dump the database from the old pod.
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- pg_dump -U resume_user -Fc resume_assistant > backup.dump
# 3. Upgrade. Helm restores the replica counts, so stop the writers again.
helm upgrade jobcopilot . -n jobcopilot -f <your-values.yaml>
kubectl -n jobcopilot scale deploy jobcopilot-backend jobcopilot-ai-service jobcopilot-ai-worker --replicas=0
kubectl -n jobcopilot rollout status statefulset/jobcopilot-postgres
# 4. Restore into an empty database: the new volume was already seeded.
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- dropdb -U resume_user --force resume_assistant
kubectl -n jobcopilot exec jobcopilot-postgres-0 -c postgresql -- createdb -U resume_user resume_assistant
kubectl -n jobcopilot exec -i jobcopilot-postgres-0 -c postgresql -- pg_restore -U resume_user -d resume_assistant --exit-on-error < backup.dump
# The dump carries the old schema. Add the tables it lacks, or the new backend never becomes Ready.
for f in V25__admin_infrastructure.sql V30__operational_error_events.sql V32__user_deletion_keeps_history.sql; do
  kubectl -n jobcopilot exec -i jobcopilot-postgres-0 -c postgresql -- psql -v ON_ERROR_STOP=1 -U resume_user -d resume_assistant \
    < "$(git rev-parse --show-toplevel)/backend/app/src/main/resources/db/migration/$f"
done
# 5. Run the same `helm upgrade` again to restore the replicas, then re-enable Argo CD automated sync.
```
