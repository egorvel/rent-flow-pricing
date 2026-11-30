# RentFlow Pricing Service

Stores equipment pricing terms and exposes authenticated CRUD, listing and cached reads.
Built with Java 25, Spring Boot, PostgreSQL/Flyway and Redis.

## Prerequisites

- Java 25 and Docker Engine with Docker Compose.
- Common cloned alongside this repository; Python 3 for its infrastructure scripts.
- `curl` for the API example and container smoke test.

Use `./mvnw` below, or an installed Maven 3.9.x.

## Run locally

Complete [Common's infrastructure setup](../rent-flow-common/README.md#setup), including the
`127.0.0.1 auth.rentflow.test` hosts entry. Start shared infrastructure:

```bash
../rent-flow-common/scripts/local-dev.sh start
```

Create a mode-0700 `.secrets/ide/` directory in the Pricing repository. The `local` profile loads
the following files automatically:

- `spring.security.oauth2.client.registration.inventory.client-secret` — link to Common's
  `.secrets/security/pricing-service-client-secret`.
- `spring.data.redis.username` and `spring.data.redis.password` — link to the matching files
  in Common's `.secrets/infrastructure/ide/pricing/`.

From this repository:

```bash
export SPRING_PROFILES_ACTIVE=local
export SERVER_PORT=8081
export SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/rentflow
export SPRING_DATASOURCE_USERNAME=pricing
export SPRING_DATASOURCE_PASSWORD=pricing-local
export INVENTORY_BASE_URL=http://localhost:8080
./mvnw -B -ntp spring-boot:run
```

These database values are development defaults. Match any overrides in
[Common's infrastructure configuration](../rent-flow-common/README.md#setup).
Only creation requires reachable Inventory.

For IntelliJ IDEA, run `com.rentflow.PricingApplication` with Java 25, this repository as the
working directory, and the environment variables above. The local profile supplies Keycloak URLs
and enables Swagger.

Stop shared infrastructure while preserving data:

```bash
../rent-flow-common/scripts/local-dev.sh stop
```

## Run with Docker Compose

For the complete service stack, use [Common's secured stack setup](../rent-flow-common/README.md#compose).

This repository's [compose.yaml](compose.yaml) starts Pricing, PostgreSQL and Redis. Set these
variables before any Compose command:

```bash
export PRICING_ISSUER_URI=http://auth.rentflow.test:8180/realms/rentflow-local
export PRICING_JWKS_URI="$PRICING_ISSUER_URI/protocol/openid-connect/certs"
export PRICING_TOKEN_URI="$PRICING_ISSUER_URI/protocol/openid-connect/token"
export PRICING_CLIENT_SECRET_FILE=/path/to/rent-flow-common/.secrets/security/runtime/pricing-recipient-secret
```

Common bootstrap prepares the UID-10001 mode-0400 recipient copy. For existing setups, run
`./scripts/local-keycloak.sh recipients apply` from Common's root. Keep the original host-owned
mode-0600 source unchanged. Compose mounts the recipient copy read-only under `/run/secrets/`.

If the Redis files are missing, run `./scripts/local-dev.sh redis prepare` from Common's root.
Set `INFRASTRUCTURE_STATE_DIR` before starting Pricing Compose if Common uses a directory other
than `../rent-flow-common/.secrets/infrastructure`.

Keycloak and Inventory must be reachable from the container. This Compose project does not join
Common's network automatically; provide a network override or host-gateway mapping and set
`INVENTORY_BASE_URL` to the reachable Inventory URL.

```bash
docker compose up --build --detach --wait
docker compose logs --follow pricing
```

Default host ports are Pricing `8081`, PostgreSQL `5432` and Redis `6379`; override with
`PRICING_PORT`, `POSTGRES_PORT` and `REDIS_PORT`. Do not run these dependencies alongside Common's
on the same ports. Stop with `docker compose down`; add `--volumes` only to permanently delete
the local database.

## Configuration

See [application.yaml](src/main/resources/application.yaml) and
[application-local.yaml](src/main/resources/application-local.yaml) for all settings.

| Variable | Purpose / default |
| --- | --- |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Required database connection |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` | Trusted issuer; supplied by the local profile |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI` | JWKS endpoint; supplied by the local profile |
| `SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_KEYCLOAK_TOKEN_URI` | Token endpoint; supplied by the local profile |
| `INVENTORY_BASE_URL` | Inventory URL; `http://inventory` |
| `REDIS_HOST`, `REDIS_PORT` | Redis connection; `localhost`, `6379` |
| `REDIS_CONNECT_TIMEOUT`, `REDIS_COMMAND_TIMEOUT` | Redis timeouts; `500ms`, `200ms` |
| `PRICING_CACHE_TTL` | Cache lifetime; `1h` |
| `SERVER_PORT` | Application port; `8080` |
| `MANAGEMENT_SERVER_PORT`, `MANAGEMENT_SERVER_ADDRESS` | Management listener; `8086`, `127.0.0.1` |
| `TRACING_EXPORT_ENABLED` | OTLP trace export; `false` |
| `TRACING_OTLP_ENDPOINT` | OTLP HTTP endpoint; `http://localhost:4318/v1/traces` |
| `TRACING_SAMPLING_PROBABILITY` | Trace sampling probability; `1.0` |

Pricing connects to the shared `rentflow` database as the `pricing` role and owns only the
`pricing` schema. Provision the database, role and schema before startup; local infrastructure
provides them for development. Flyway applies [versioned migrations](src/main/resources/db/migration)
automatically. Shipped migrations are append-only.

For deployment settings, cutover and credential rotation, see the
[security design](.specs/security/design.md#10-verification-common-handoff-and-rollout).
Do not activate the `local` profile in deployed environments; use explicit HTTPS URLs and
file-delivered credentials. After Common's `rotate-client pricing-service`, recreate Pricing
(or restart the IDEA process) to load the replacement secret.

## API and health

| Resource | Local URL |
| --- | --- |
| Pricing API | `http://localhost:8081/api/v1/pricing` |
| Swagger UI (local profile) | <http://localhost:8081/swagger-ui.html> |
| OpenAPI (local profile) | <http://localhost:8081/v3/api-docs> |
| Public probes | `http://localhost:8081/livez`, `http://localhost:8081/readyz` |
| Management health | `http://localhost:8086/actuator/health` |
| Prometheus | `http://localhost:8086/actuator/prometheus` |

Use Swagger **Authorize** to sign in through Keycloak with PKCE. CUSTOMER can read/list; STAFF
can also create, replace and delete. See the [permission matrix](.specs/security/design.md#3-permission-matrix-and-capability-policy)
for exact roles and approved clients. `401` means missing/invalid authentication; `403` means
denied access. Inventory authentication failures return `502` or `503`.

`GET /api/v1/pricing/{serialNumber}` reads PostgreSQL directly. Append `/cached` for a cached
read, or use `POST /api/v1/pricing/batch/cached` with an array of 1–100 serial numbers. Cached
values can remain stale until their TTL expires; use the direct GET for the latest committed
price. Redis failures fall back to PostgreSQL. See the [cache contract](.specs/pricing-cache/design.md#2-http-contract)
for batch behavior and consistency details.

Readiness depends on PostgreSQL; liveness does not. Management is private and unpublished in
Compose. Swagger/OpenAPI are disabled outside the local profile by default.

### Example

Set `PRICING_CURL_CONFIG` to a private mode-0600 curl config file containing
`header = "Authorization: Bearer <access-token>"`. Use a staff token and keep the file outside
version control. This caller token is separate from Pricing's outbound client secret.

With `DRILL-001` already present in Inventory:

```bash
curl --config "$PRICING_CURL_CONFIG" --fail-with-body --include \
  --request POST 'http://localhost:8081/api/v1/pricing' \
  --header 'Content-Type: application/json' \
  --data '{"serialNumber":"DRILL-001","price":125.50,"weekendRate":1.25,"longRentalCondition":7,"longRentalDiscount":0.1,"deposit":300.00}'
```

Use Swagger for the remaining requests and schemas.

## Observability

Prometheus metrics, ECS JSON logs and OTLP traces integrate with
[Common's observability stack](../rent-flow-common/README.md#observability).
Set `TRACING_EXPORT_ENABLED=true` and a collector endpoint reachable from the application.

Scrape container metrics without publishing management:

```bash
docker compose exec --no-TTY pricing \
  curl --fail --silent --show-error http://localhost:8086/actuator/prometheus
```

Metric definitions, log/trace behavior and investigation guidance live in the
[observability spec](.specs/observability/design.md).

## Build and verify

Docker must be running for PostgreSQL/Redis Testcontainers:

```bash
./mvnw -B -ntp clean verify
```

This checks formatting, unit tests, architecture and integration/OpenAPI contracts. The executable
artifact is `target/pricing.jar`. If formatting fails, run `./mvnw -B -ntp spotless:apply`, then
repeat verification.

Run the isolated container smoke test (Linux, Java 25, Docker Compose, `curl` and `setfacl`):

```bash
POSTGRES_PORT=0 REDIS_PORT=0 ./scripts/container-smoke-test.sh
```

The smoke test needs no Common credentials and cleans up its containers and volumes.
Cross-service checks run in Common.
