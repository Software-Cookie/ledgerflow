#!/usr/bin/env bash
# Creates the production secret with random values. Run once on the VM. Nothing here is ever committed.
set -euo pipefail
NS="${1:-ledgerflow}"
rand() { openssl rand -base64 48 | tr -d '\n/+=' | cut -c1-"$1"; }

DB_PASSWORD="$(rand 32)"
JWT_SECRET="$(rand 64)"
WEBHOOK_SECRET="whsec_$(rand 40)"
GRAFANA_PASSWORD="$(rand 20)"

kubectl -n "$NS" create secret generic ledgerflow-secrets \
  --from-literal=DB_PASSWORD="$DB_PASSWORD" \
  --from-literal=LEDGERFLOW_GATEWAY_JWT_SECRET="$JWT_SECRET" \
  --from-literal=PAYMENT_WEBHOOK_SECRET="$WEBHOOK_SECRET" \
  --from-literal=GF_SECURITY_ADMIN_PASSWORD="$GRAFANA_PASSWORD" \
  --dry-run=client -o yaml | kubectl apply -f -

echo "Secret ledgerflow-secrets created in namespace $NS."
echo "Grafana admin password: $GRAFANA_PASSWORD   (store it in your password manager)"
