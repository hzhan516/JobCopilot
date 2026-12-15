#!/bin/bash
# =============================================================================
# generate-secrets.sh — print the Kubernetes Secret manifest for a variable file
# =============================================================================
# Usage: ./generate-secrets.sh <variable-file> [namespace] [secret-name]
# Pipe the output to: kubectl apply --server-side -f -
# The file is validated first and is never executed; no value has a default.
set -euo pipefail

exec python3 "$(dirname "$0")/../../../../scripts/deploy.py" secret \
    --env-file "${1:?usage: $0 <variable-file> [namespace] [secret-name]}" \
    --namespace "${2:-jobcopilot}" \
    --secret-name "${3:-jobcopilot-secrets}"
