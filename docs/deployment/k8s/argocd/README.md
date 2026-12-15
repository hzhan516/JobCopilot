# ArgoCD GitOps Deployment

> [English](README.md) | [简体中文](../../../i18n/zh-Hans-CN/deployment/k8s/argocd/README.md) | [繁體中文](../../../i18n/zh-Hant-TW/deployment/k8s/argocd/README.md)

## Overview

This directory provides ArgoCD `Application` manifests for managing the JobCopilot platform through GitOps.

## Architecture

```
┌─────────────────────────────────────────┐
│  ArgoCD Root Application                │
│  (app-of-apps/jobcopilot-root)   │
└─────────────┬───────────────────────────┘
              │ manages
    ┌─────────┼─────────┐
    ▼         ▼         ▼
┌───────┐ ┌───────┐ ┌───────┐
│  dev  │ │staging│ │  prod │
└───────┘ └───────┘ └───────┘
```

## Prerequisites

- ArgoCD 2.10+ installed on your cluster
- Git repository containing this project
- kubectl access to the ArgoCD namespace (default: `argocd`)

## Setup

### 1. Update Repository URLs

Edit all files under `applications/` and `app-of-apps/` to point to your actual Git repository:

```yaml
source:
  repoURL: "https://github.com/<owner>/<repo>.git"
  targetRevision: "main"  # or a release branch/tag
```

> **Before applying:** `repoURL` is a placeholder (`https://github.com/<owner>/<repo>.git`) and must be replaced with your repository, otherwise Argo CD cannot sync. Helm parameters such as `ingress.host` and `ingress.className` (default `traefik`) are set under `source.helm.parameters`.

### 2. Deploy the Root Application

```bash
kubectl apply -f app-of-apps/jobcopilot-root.yaml
```

This creates the root Application which automatically manages the dev, staging, and prod Applications.

### 3. Access ArgoCD UI

```bash
kubectl port-forward svc/argocd-server -n argocd 8080:443
# Open https://localhost:8080 in browser
```

## Environment Configuration

| Environment | Namespace | Sync Policy | Auto-Sync | Replicas |
|-------------|-----------|-------------|-----------|----------|
| **dev** | `jobcopilot-dev` | Automatic | Yes | 1 (minimal) |
| **staging** | `jobcopilot-staging` | Automatic | Yes | 2 (production-like) |
| **prod** | `jobcopilot-prod` | Manual | No | 3 (full production) |

### Dev

- Uses `values-minimal.yaml`
- Data lives on `emptyDir` (from `values-minimal.yaml`) and is lost when a Pod is recreated; this is intentional for dev
- Automatic sync and prune
- Single-node resources
- Embedded middleware

### Staging

- Uses `values-production.yaml`
- Automatic sync
- Multi-replica but reduced resources
- Can use managed or embedded middleware

### Prod

- Uses `values-production.yaml`
- **Manual sync** -- requires operator approval in ArgoCD UI
- Full replica counts and resource limits
- Managed middleware recommended
- `ignoreDifferences` configured for HPA-driven replica changes

## Adding a New Environment

1. Copy `applications/jobcopilot-dev.yaml`
2. Rename to `jobcopilot-<env>.yaml`
3. Update:
   - `metadata.name`
   - `destination.namespace`
   - `source.helm.valueFiles`
   - `source.helm.parameters` (host, replicas, etc.)
   - `syncPolicy` as needed
4. Add the new file to Git
5. ArgoCD root app will auto-sync it

## Secret Management with ArgoCD

Never store plain secrets in Git. Options:

1. **Pre-create Secrets** in target namespaces
   ```bash
   kubectl create secret generic jobcopilot-secrets \
     --namespace=jobcopilot-prod \
     --from-literal=JWT_SECRET=...
   ```
   Then set `secrets.existingSecret` in values.

2. **External Secrets Operator** + ArgoCD
   - Install ESO in cluster
   - Create `ExternalSecret` resources (can be stored in Git)
   - ESO syncs from cloud secret stores

3. **Sealed Secrets** (Bitnami)
   - Encrypt secrets with `kubeseal`
   - Store encrypted `SealedSecret` in Git
   - Controller decrypts to regular Secret

## Syncing Strategies

> **Before upgrading** an installation whose backend keeps uploads on its pod disk (releases before this one), turn automatic sync off and [migrate the uploads](../../upload-migration.md). A sync cannot check files inside pods and would destroy them.

### Automatic Sync

```yaml
syncPolicy:
  automated:
    prune: true      # Remove resources not in Git
    selfHeal: true   # Revert manual changes
```

### Manual Sync

```yaml
syncPolicy:
  automated:
    prune: false
    selfHeal: false
```

Use ArgoCD UI or CLI to sync:
```bash
argocd app sync jobcopilot-prod
```

## Monitoring

View sync status:
```bash
argocd app list
argocd app get jobcopilot-prod
```

Check for drift:
```bash
argocd app diff jobcopilot-prod
```
