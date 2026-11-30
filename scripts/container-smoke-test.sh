#!/usr/bin/env bash

set -Eeuo pipefail
umask 077

readonly PROJECT_NAME="rentflow-pricing-smoke-$$"
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
STATE_DIR="$(mktemp --directory --tmpdir pricing-smoke.XXXXXXXX)"
FIXTURE_PID=""
BASE_URL=""
export PRICING_PORT="${PRICING_PORT:-0}"

cd "$PROJECT_ROOT"

compose() {
    docker compose --project-name "$PROJECT_NAME" --file compose.yaml --file "$STATE_DIR/compose.yaml" "$@"
}

cleanup() {
    if [[ -f "$STATE_DIR/compose.yaml" ]]; then
        compose down --volumes --remove-orphans >/dev/null 2>&1 || true
    fi
    if [[ -n "$FIXTURE_PID" ]]; then
        kill "$FIXTURE_PID" >/dev/null 2>&1 || true
        wait "$FIXTURE_PID" >/dev/null 2>&1 || true
    fi
    rm --recursive --force -- "$STATE_DIR"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

for command in docker curl java setfacl; do
    command -v "$command" >/dev/null 2>&1 || { printf 'ERROR: %s is required\n' "$command" >&2; exit 1; }
done
docker compose version >/dev/null 2>&1 || { printf 'ERROR: Docker Compose is required\n' >&2; exit 1; }

# Compile the reusable fixture; never use a developer realm or Compose service fixture.
./mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile="$STATE_DIR/classpath" \
    >"$STATE_DIR/fixture-build.log" 2>&1 || {
    printf 'ERROR: signing fixture build failed; Java 25 is required\n' >&2
    exit 1
}
java -cp "target/test-classes:target/classes:$(cat "$STATE_DIR/classpath")" \
    com.rentflow.support.SmokeSigningRunner "$STATE_DIR" >"$STATE_DIR/fixture.log" 2>&1 &
FIXTURE_PID="$!"
for ((attempt=0; attempt<60; attempt++)); do
    [[ -f "$STATE_DIR/ready" ]] && break
    kill -0 "$FIXTURE_PID" 2>/dev/null || { printf 'ERROR: signing fixture failed\n' >&2; exit 1; }
    sleep 1
done
[[ -f "$STATE_DIR/ready" ]] || { printf 'ERROR: signing fixture startup timed out\n' >&2; exit 1; }

# Only generated nonsecret endpoint values are sourced; tokens stay in the private curl file.
set -a
source "$STATE_DIR/environment"
set +a
export PRICING_CLIENT_SECRET_FILE="$STATE_DIR/client-secret"
# Permit only the production non-root UID to read the bind-mounted secret. Its parent stays 0700.
setfacl --modify user:10001:r "$PRICING_CLIENT_SECRET_FILE" "$STATE_DIR/spring.data.redis.username" "$STATE_DIR/spring.data.redis.password"
setfacl --modify user:999:r "$STATE_DIR/users.acl" "$STATE_DIR/monitor.password"
export PRICING_SMOKE_STATE_DIR="$STATE_DIR"

cat >"$STATE_DIR/compose.yaml" <<'YAML'
services:
  pricing:
    environment:
      SPRING_PROFILES_ACTIVE: test
    extra_hosts:
      - "host.docker.internal:host-gateway"
secrets:
  redis_users_acl:
    file: ${PRICING_SMOKE_STATE_DIR}/users.acl
  redis_monitor_password:
    file: ${PRICING_SMOKE_STATE_DIR}/monitor.password
  pricing_redis_username:
    file: ${PRICING_SMOKE_STATE_DIR}/spring.data.redis.username
  pricing_redis_password:
    file: ${PRICING_SMOKE_STATE_DIR}/spring.data.redis.password
YAML

assert_http_status() {
    local expected="$1" path="$2" credential="${3:-}" method="${4:-GET}"
    local options=()
    [[ -n "$credential" ]] && options+=(--config "$credential")
    local actual
    actual="$(curl --silent --output /dev/null --write-out '%{http_code}' --max-time 8 \
        "${options[@]}" --request "$method" "${BASE_URL}${path}")"
    [[ "$actual" == "$expected" ]] || {
        printf 'ERROR: %s %s returned HTTP %s instead of %s\n' "$method" "$path" "$actual" "$expected" >&2
        exit 1
    }
}

compose config --quiet
compose up --build --detach --wait --wait-timeout 120
binding="$(compose port pricing 8080 | head --lines=1)"
BASE_URL="http://127.0.0.1:${binding##*:}"

assert_http_status 200 /livez
assert_http_status 200 /readyz
assert_http_status 401 /api/v1/pricing
assert_http_status 200 /api/v1/pricing "$STATE_DIR/customer.curl"
assert_http_status 404 /api/v1/pricing/SMOKE-MISSING "$STATE_DIR/customer.curl"
assert_http_status 404 /api/v1/pricing/SMOKE-MISSING/cached "$STATE_DIR/customer.curl"
assert_http_status 403 /api/v1/pricing "$STATE_DIR/customer.curl" POST
assert_http_status 403 /actuator/prometheus "$STATE_DIR/customer.curl"
assert_http_status 401 /actuator/health
assert_http_status 401 /v3/api-docs
assert_http_status 200 /.well-known/oauth-protected-resource

pricing_container="$(compose ps --quiet pricing)"
management_binding="$(docker inspect \
    --format '{{with index .HostConfig.PortBindings "8086/tcp"}}{{json .}}{{end}}' "$pricing_container")"
[[ -z "$management_binding" ]] || { printf 'ERROR: management port is published\n' >&2; exit 1; }
compose exec --no-TTY pricing curl --fail --silent --show-error --max-time 5 \
    http://127.0.0.1:8086/actuator/prometheus >/dev/null
[[ "$(compose exec --no-TTY pricing id --user)" == 10001 ]] || {
    printf 'ERROR: Pricing is not running as its unprivileged UID\n' >&2; exit 1;
}

if [[ "${PRICING_SMOKE_FAIL_AFTER_START:-0}" == 1 ]]; then
    printf 'Intentional smoke failure for cleanup verification\n' >&2
    exit 1
fi
printf 'Container smoke verification passed\n'
