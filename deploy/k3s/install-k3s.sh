#!/usr/bin/env bash
# Run ON the Oracle Cloud Ampere VM (Ubuntu 22.04/24.04, arm64) as a sudo-capable user.
# Installs k3s (with Traefik + local-path storage + metrics-server), Helm and cert-manager.
set -euo pipefail

echo "==> Opening ports 80/443 in the OS firewall (Oracle images ship restrictive iptables rules)"
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 80 -j ACCEPT
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 443 -j ACCEPT
sudo apt-get update -y && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y iptables-persistent git apache2-utils
sudo netfilter-persistent save

echo "==> Installing k3s (single node)"
curl -sfL https://get.k3s.io | sh -s - --write-kubeconfig-mode 644
mkdir -p "$HOME/.kube"
sudo cp /etc/rancher/k3s/k3s.yaml "$HOME/.kube/config"
sudo chown "$USER" "$HOME/.kube/config"
export KUBECONFIG="$HOME/.kube/config"
kubectl wait --for=condition=Ready node --all --timeout=180s

echo "==> Installing Helm"
curl -fsSL https://raw.githubusercontent.com/helm/helm/main/scripts/get-helm-3 | bash

echo "==> Installing cert-manager (Let's Encrypt certificates for the ingress)"
helm repo add jetstack https://charts.jetstack.io --force-update
helm upgrade --install cert-manager jetstack/cert-manager \
  --namespace cert-manager --create-namespace \
  --set crds.enabled=true \
  --set resources.requests.cpu=10m --set resources.requests.memory=64Mi
kubectl -n cert-manager rollout status deploy/cert-manager --timeout=180s

kubectl create namespace ledgerflow --dry-run=client -o yaml | kubectl apply -f -
echo "==> Done. Next: ./create-secrets.sh, then helm upgrade --install (see README.md)."
