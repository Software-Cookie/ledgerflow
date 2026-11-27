#!/usr/bin/env bash
# Nightly logical backup of every LedgerFlow database. Run ON the VM. Keeps the last KEEP_DAYS files locally;
# copy them somewhere off the machine as well (object storage, another machine).
#   ./deploy/k3s/backup-postgres.sh [namespace=ledgerflow] [release=ledgerflow]
# Cron (02:30 every night):
#   (crontab -l 2>/dev/null; echo "30 2 * * * $HOME/ledgerflow/deploy/k3s/backup-postgres.sh >> $HOME/backups/backup.log 2>&1") | crontab -
set -euo pipefail
NS="${1:-ledgerflow}"
RELEASE="${2:-ledgerflow}"
DIR="${BACKUP_DIR:-$HOME/backups}"
KEEP_DAYS="${KEEP_DAYS:-14}"
export KUBECONFIG="${KUBECONFIG:-$HOME/.kube/config}"

mkdir -p "$DIR"
FILE="$DIR/ledgerflow-$(date +%Y-%m-%d-%H%M).sql.gz"
kubectl -n "$NS" exec "$RELEASE-postgres-0" -- pg_dumpall -U ledgerflow --clean --if-exists | gzip > "$FILE.part"
# Only keep files that are complete and not suspiciously small.
if [ "$(stat -c %s "$FILE.part")" -lt 1024 ]; then
  echo "$(date -Is) backup too small, keeping previous ones" >&2
  rm -f "$FILE.part"
  exit 1
fi
mv "$FILE.part" "$FILE"
find "$DIR" -name 'ledgerflow-*.sql.gz' -mtime +"$KEEP_DAYS" -delete
echo "$(date -Is) wrote $FILE ($(du -h "$FILE" | cut -f1))"
