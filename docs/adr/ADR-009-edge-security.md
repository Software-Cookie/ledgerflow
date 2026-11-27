# ADR-009: JWT at the gateway, identity headers inside, gateway as the trust boundary

* Status: Accepted · Date: 2026-10-29

## Decision
* Spring Cloud Gateway (reactive) validates HS256 JWTs (issuer, expiry, signature), maps `roles` to authorities and
  enforces coarse rules: `/api/ledger/**`, `/api/admin/**`, `/api/payments/admin/**` need `ADMIN`.
* A global filter **removes** client-sent `X-Customer-Id`, `X-Customer-Email`, `X-User-Roles` and sets them from the
  token. Services authorise on those headers (own-order checks return 404, not 403, to avoid leaking existence).
* Rate limiting: Redis token bucket per user (per IP when anonymous), shared by all gateway replicas.
* Webhooks are not JWT-protected; they are authenticated by HMAC-SHA256 signatures with a 5-minute timestamp window
  and event-id dedupe (replay protection). Signatures are compared in constant time.
* Login checks a BCrypt hash even for unknown users (timing does not reveal valid usernames).
* `/internal/**` and `/actuator/**` of services are never routed; Kubernetes NetworkPolicy only admits traffic from
  the same namespace and the ingress controller.

## Consequences / next steps
* Services trust the network inside the namespace. Production hardening: mTLS between pods (Linkerd/Istio), or
  forwarding the JWT and validating it in each service (zero trust).
* Demo users live in config with BCrypt hashes. Real deployments use an IdP (Keycloak, Auth0, Google Identity) issuing
  RS256 tokens verified via JWKS - a configuration change in `SecurityConfig`.
