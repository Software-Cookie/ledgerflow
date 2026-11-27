# Deploy LedgerFlow for free: k3s on an Oracle Cloud Always Free VM

Total cost: **0**. Everything below uses Oracle Cloud's Always Free tier, DuckDNS, Let's Encrypt and GitHub's free
tier (Actions + GHCR for public repositories).

```
Internet --443--> Oracle VM (Ampere A1, 4 OCPU, 24 GB, Ubuntu, arm64)
                    k3s: Traefik ingress + cert-manager
                      web console, api-gateway, 6 services, Postgres, Redpanda, Redis, Prometheus, Grafana, Jaeger
```

## 1. Create the VM (Oracle Cloud console)

1. Sign up at cloud.oracle.com (a card is needed for identity checks; Always Free resources are never charged).
2. **Compute > Instances > Create instance**
   - Image: **Canonical Ubuntu 24.04** (aarch64)
   - Shape: **VM.Standard.A1.Flex**, 4 OCPU, 24 GB memory (the full free allowance)
   - Boot volume: 100 GB (free tier allows up to 200 GB total)
   - Add your SSH public key
3. **Networking > Virtual cloud networks > your VCN > Security lists > Default** - add ingress rules:
   - Source `0.0.0.0/0`, TCP, destination port **80**
   - Source `0.0.0.0/0`, TCP, destination port **443**
   (Keep 22 restricted to your IP if you can. Do **not** open 6443, 5432, 9092.)
4. Note the instance's public IP.

> "Out of capacity" for A1 in your region? Retry later or pick another availability domain; it is common.

## 2. Domain names (DuckDNS, free)

Log in at duckdns.org, create three subdomains and point them at the VM's IP:
`ledgerflow`, `ledgerflow-grafana`, `ledgerflow-jaeger` -> `ledgerflow.duckdns.org` etc.

## 3. Install k3s, Helm, cert-manager

```bash
ssh ubuntu@<vm-ip>
git clone https://github.com/<you>/ledgerflow.git && cd ledgerflow
chmod +x deploy/k3s/*.sh
./deploy/k3s/install-k3s.sh
./deploy/k3s/create-secrets.sh ledgerflow
# optional: keep DuckDNS updated
(crontab -l 2>/dev/null; echo "*/10 * * * * DUCKDNS_TOKEN=<token> DUCKDNS_DOMAINS=ledgerflow,ledgerflow-grafana,ledgerflow-jaeger $HOME/ledgerflow/deploy/k3s/duckdns-update.sh") | crontab -
```

## 4. Deploy

Images are published to GHCR by the release workflow (`git tag v0.1.0 && git push --tags`). Make the packages
public once (GitHub > your profile > Packages > each ledgerflow-* package > Package settings > Public), or create an
`imagePullSecret`.

```bash
helm upgrade --install ledgerflow deploy/helm/ledgerflow -n ledgerflow \
  -f deploy/helm/ledgerflow/values-prod.yaml \
  --set image.owner=<your-github-user> --set image.tag=0.1.0 \
  --set ingress.host=ledgerflow.duckdns.org \
  --set ingress.grafanaHost=ledgerflow-grafana.duckdns.org \
  --set ingress.jaegerHost=ledgerflow-jaeger.duckdns.org \
  --set certManager.email=<you@example.com> \
  --set-string ingress.jaegerBasicAuth="$(htpasswd -nb ops '<choose-a-password>')"

kubectl -n ledgerflow get pods -w          # JVMs take ~60-90 s on ARM
kubectl -n ledgerflow get certificate      # READY=True after Let's Encrypt validated (1-2 min)
```

Open `https://ledgerflow.duckdns.org`. **Change the demo users** before sharing the link: generate new BCrypt
hashes and pass them with `--set ledgerflow...` or edit the gateway config; the demo passwords are public.

## 5. Memory budget (fits in 24 GB with room to spare)

| Component | Request | Limit |
|---|---|---|
| 7 Java services | ~3 GB | ~4.3 GB |
| Postgres | 512 Mi | 1.5 Gi |
| Redpanda (`--memory 1G`) | 1.25 Gi | 1.5 Gi |
| Prometheus + Grafana + Jaeger | ~0.8 Gi | ~1.5 Gi |
| Redis, Mailpit, web | ~0.1 Gi | ~0.3 Gi |

JVMs use `-XX:MaxRAMPercentage=70` so the heap scales with the container limit instead of the node size.

## 6. Continuous deployment (GitHub Actions)

`.github/workflows/release.yml` runs on every `v*` tag: builds the jars, builds multi-arch images
(linux/amd64 + linux/arm64) with buildx, pushes them to GHCR, then SSHes into the VM and runs `helm upgrade`.
Repository secrets to add (Settings > Secrets and variables > Actions):

| Secret | Value |
|---|---|
| `DEPLOY_HOST` | VM public IP |
| `DEPLOY_USER` | `ubuntu` |
| `DEPLOY_SSH_KEY` | private key whose public half is in `~/.ssh/authorized_keys` on the VM |
| `LEDGERFLOW_DOMAIN` | `ledgerflow.duckdns.org` |

## 7. Prove it: chaos on the real cluster

```bash
k6 run -e BASE_URL=https://ledgerflow.duckdns.org loadtest/orders.js &   # load
./chaos/k8s-chaos.sh ledgerflow 600                                       # kill payment/ledger pods for 10 min
```
The chaos script ends by triggering a reconciliation run and printing the report: expect `"status": "OK"`.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Browser cannot connect at all | VCN security list missing 80/443, or OS iptables (re-run step 3) |
| Certificate stays `READY=False` | DNS not pointing at the VM yet; `kubectl describe challenge -A` |
| Pods `ImagePullBackOff` | GHCR packages still private, or wrong `image.owner` |
| Pods restart with `OOMKilled` | raise that service's `resources.limits.memory` in values-prod.yaml |
| Orders stay `PENDING` | `kubectl logs deploy/ledgerflow-order-service`; check Redpanda pod is Ready |
