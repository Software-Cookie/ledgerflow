#!/usr/bin/env bash
# Chaos for the real cluster: for DURATION seconds, force-kill a random payment-service or ledger-service pod
# (no grace period = like a node crash), then let Kubernetes reschedule it. Run a load test at the same time.
# At the end: wait for in-flight sagas to settle, run reconciliation and print the verdict.
#
#   ./chaos/k8s-chaos.sh [namespace=ledgerflow] [duration_seconds=600] [base_url=http://localhost:8080]
set -euo pipefail
NS="${1:-ledgerflow}"
DURATION="${2:-600}"
BASE_URL="${3:-${BASE_URL:-http://localhost:8080}}"
TARGETS=(payment-service ledger-service)
END=$(( $(date +%s) + DURATION ))
KILLS=0

echo "Chaos in namespace $NS for ${DURATION}s against ${TARGETS[*]}"
while [ "$(date +%s)" -lt "$END" ]; do
  target=${TARGETS[$RANDOM % ${#TARGETS[@]}]}
  pod=$(kubectl -n "$NS" get pods -l "app.kubernetes.io/name=$target" -o jsonpath='{.items[0].metadata.name}' 2>/dev/null || true)
  if [ -n "$pod" ]; then
    echo "$(date +%T) kill -9 $pod"
    kubectl -n "$NS" delete pod "$pod" --grace-period=0 --force >/dev/null 2>&1 || true
    KILLS=$((KILLS + 1))
  fi
  sleep $(( 20 + RANDOM % 40 ))
done

echo "Killed $KILLS pods. Waiting for all deployments to be ready again..."
kubectl -n "$NS" rollout status deploy --timeout=300s >/dev/null
echo "Letting in-flight sagas settle (90 s)..."
sleep 90

TOKEN=$(curl -fsS -X POST "$BASE_URL/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"${ADMIN_USER:-admin}\",\"password\":\"${ADMIN_PASSWORD:-admin}\"}" | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')
REPORT=$(curl -fsS -X POST "$BASE_URL/api/ledger/reconciliation/runs" -H "Authorization: Bearer $TOKEN")
echo "$REPORT"
if echo "$REPORT" | grep -q '"status":"OK"'; then
  echo "RESULT: OK - 0 lost orders, 0 double charges, ledger balanced, after $KILLS pod kills."
else
  echo "RESULT: DISCREPANCIES - see report above." >&2
  exit 1
fi
