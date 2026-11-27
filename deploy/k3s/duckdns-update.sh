#!/usr/bin/env bash
# Keeps the DuckDNS records pointing at this VM. Install with:
#   (crontab -l 2>/dev/null; echo "*/10 * * * * DUCKDNS_TOKEN=... DUCKDNS_DOMAINS=ledgerflow,ledgerflow-grafana,ledgerflow-jaeger $HOME/ledgerflow/deploy/k3s/duckdns-update.sh") | crontab -
set -euo pipefail
: "${DUCKDNS_TOKEN:?set DUCKDNS_TOKEN}"
: "${DUCKDNS_DOMAINS:?set DUCKDNS_DOMAINS, comma separated, without .duckdns.org}"
curl -fsS "https://www.duckdns.org/update?domains=${DUCKDNS_DOMAINS}&token=${DUCKDNS_TOKEN}&ip=" && echo
