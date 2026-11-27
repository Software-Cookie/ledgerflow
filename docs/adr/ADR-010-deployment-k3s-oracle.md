# ADR-010: Single-node k3s on an Oracle Cloud Always Free Ampere VM

* Status: Accepted · Date: 2026-10-29

## Context
Budget is zero. The system needs ~8 GB RAM including Kafka, Postgres and observability.

## Decision
* Oracle Always Free **VM.Standard.A1.Flex, 4 OCPU / 24 GB** (arm64) running **k3s** (Traefik, local-path storage,
  metrics-server built in), Helm chart in `deploy/helm/ledgerflow`, cert-manager + Let's Encrypt, DuckDNS names.
* Multi-arch images (amd64 + arm64) built once by GitHub Actions with buildx and pushed to GHCR.
* JVMs size their heap from the container limit (`-XX:MaxRAMPercentage=70`), SerialGC for small heaps.
* Data stores run in the cluster as StatefulSets with PVCs (single replica).

## Alternatives
Render/Fly/Railway free tiers (too little RAM for Kafka, sleep on idle), GKE Autopilot / EKS (not free), a managed
Kafka free tier (limits, vendor lock-in). k3s gives the real Kubernetes API for the same skills.

## Consequences
* Single node = no HA. Node loss means downtime, not data loss (PVCs on the boot volume; back it up).
* Production path: 3 nodes, Redpanda 3 brokers RF=3, Postgres with streaming replica (CloudNativePG), Argo CD.
