# Pricing security implementation and acceptance

Date: 2026-11-16.
Scope: Pricing T1, T2 and T3. Common C1 is pending a separate Common-scoped request.

## Verification record

Full lifecycle: **BUILD SUCCESS** on 2026-11-16 at 17:28:53 Europe/Warsaw, using Java 25.0.2.
Surefire XML reports **109 unit tests**; Failsafe XML reports **144 integration tests**.
Both suites have zero failures, errors and skips; Spotless passed. This is the final lifecycle
including the generated Swagger PKCE check and authentication-error privacy assertions.

After removing duplicate decoder conversion checks, the full lifecycle again reported
**BUILD SUCCESS** at 19:31:58 Europe/Warsaw on 2026-11-16 with the same 253 tests passing
and no failures, errors or skips. Spotless was applied before this verification.

The subsequent Inventory registration refactor was checked with `mvn -B -ntp clean verify`
at 21:02:27 Europe/Warsaw on 2026-11-16. All 111 unit tests passed; 146 of 147 integration
tests passed, including all three new Boot registration tests and all 20 Inventory OAuth
tests. The lifecycle reported **BUILD FAILURE** because the existing
`SecurityIT.validatesSignaturesAlgorithmsTypesClaimShapesAndBothAudienceRepresentations`
expects 401 for audience `["pricing-api", ""]`, while the current JWT decoder returns 200.
The JWT decoder and that assertion were already in this state before the registration
refactor and were left unchanged. This run does not establish a passing full lifecycle.

On 2026-11-17 at 17:52:22 Europe/Warsaw, after updating the subject-normalization policy and
tests, `mvn -B -ntp clean verify` reported **BUILD FAILURE**: all 111 unit tests and 147 of 148
integration tests passed, with no errors or skips. The new
`SecurityIT.acceptsNumericSubjectAfterDefaultDecoderNormalization` passed, asserting decoded
subject `"42"` and HTTP 200 for a signed token with numeric subject 42. The only failure remains
the empty audience entry rejection assertion; its production fix was deliberately not applied
at the user's request. Production Java files were not changed for the subject-policy update.
The [subject-policy specification review](eval-reports/eval-report-2026-11-17-1751.md) records
9 PASS / 0 WEAK / 0 FAIL separately from the failing execution gate.

After applying the audience-entry validation fix, `mvn -B -ntp clean verify` reported
**BUILD SUCCESS** on 2026-11-17 at 17:56:45 Europe/Warsaw using Java 25.0.2. All 111 unit tests
and 148 integration tests passed, with zero failures, errors or skips; Spotless passed.
PricingJwtValidatorTest now covers empty and whitespace-only audience entries alongside valid
scalar/multiple-audience representations. SecurityIT's signed empty-audience rejection and
numeric-subject acceptance assertions both passed.
The basic container smoke rerun also reported `Container smoke verification passed` and exited
with status 0. Read-back of its Compose project label found zero remaining containers, volumes
or networks.

After removing the explicit inventoryAuthorizedClients bean, `mvn -B -ntp clean verify`
reported **BUILD SUCCESS** on 2026-11-17 at 18:16:59 Europe/Warsaw using Java 25.0.2.
The current workspace ran 111 unit tests and 147 integration tests, with zero failures,
errors or skips; Spotless passed. Existing InventoryOAuthIT token reuse, renewal and
401/403 eviction/retention tests passed with Boot's default authorized-client service.
The corresponding basic container smoke also passed and exited with status 0; read-back
confirmed no remaining smoke-owned containers, volumes or networks.

After simplifying token-response conversion, `mvn -B -ntp clean verify` reported
**BUILD SUCCESS** on 2026-11-17 at 18:33:42 Europe/Warsaw using Java 25.0.2. All 111 unit tests
and 150 integration tests passed, with zero failures, errors or skips; Spotless passed after
applying its required line wrapping and rerunning the full lifecycle. The token-response
rejection matrix now also covers blank access tokens, DPoP and negative expiry.
The corresponding basic container smoke passed and exited with status 0. Read-back confirmed
zero remaining containers, volumes or networks for its isolated Compose project.

After moving Inventory resource transport settings to application.yaml, `mvn -B -ntp clean verify`
reported **BUILD SUCCESS** on 2026-11-17 at 20:51:31 Europe/Warsaw using Java 25.0.2.
All 111 unit tests and 150 integration tests passed, with zero failures, errors or skips;
Spotless passed. Existing InventoryOAuthIT redirect rejection and authentication-recovery
assertions passed with Boot configuring the resource request factory from properties.
The corresponding basic container smoke passed and exited with status 0; read-back confirmed
zero remaining smoke-owned containers, volumes or networks.

After switching the Inventory service principal to RequestAttributePrincipalResolver,
`mvn -B -ntp clean verify` reported **BUILD SUCCESS** on 2026-11-17 at 21:30:35 Europe/Warsaw
using Java 25.0.2. All 111 unit tests and 150 integration tests passed, with zero failures,
errors or skips; Spotless passed. InventoryOAuthIT verified cross-user/no-request token reuse,
30s renewal and 401/403 eviction/retention with the principal supplied through default
Inventory request attributes.
The corresponding basic container smoke passed and exited with status 0; read-back found
zero remaining smoke-owned containers, volumes or networks.

After adding the optional `.secrets/ide/` config-tree import to the local profile,
`mvn -B -ntp clean verify` reported **BUILD SUCCESS** on 2026-11-17 at 23:13:22 Europe/Warsaw
using Java 25.0.2. All 111 unit tests and 150 integration tests passed, with zero failures,
errors or skips; Spotless passed. README host-run instructions now use the automatic local
import and reserve SPRING_CONFIG_IMPORT for a custom directory.
The first container smoke attempt encountered an occupied host Redis port 6379. A rerun with
POSTGRES_PORT=0, REDIS_PORT=0 and PRICING_PORT=0 reported `Container smoke verification passed`
and exited with status 0, without stopping existing services. Read-back of both smoke project
labels found zero remaining containers, volumes or networks.

Verification uses installed Java 25 with `mvn -B -ntp clean verify`, including unit tests,
ArchUnit, PostgreSQL/Redis integration tests and Spotless, without skip flags. Tests use
ephemeral signing/JWKS/token fixtures and isolated databases, independently of a developer realm.
Container verification uses `scripts/container-smoke-test.sh` with a host signing runner and
only Pricing/PostgreSQL/Redis application services; it runs Pricing as UID 10001. Tokens and
temporary credentials stay in private files, memory and read-only recipient mounts.

The final formatted implementation's normal smoke reported
`Container smoke verification passed`. The deliberate
`PRICING_SMOKE_FAIL_AFTER_START=1` run reached its intended failure after all assertions and
exited with status 1 to exercise cleanup. Read-back of the three completed normal/intentional-failure project labels found zero
containers, volumes or networks; no signing runner or temporary smoke directory remained.
The final image rerun also reported `Container smoke verification passed`; its process exited
successfully and its final project-label/process/directory cleanup was checked separately.

No Common policy, running developer realm, sibling application or infrastructure environment
was changed. Real-provider Pricing acceptance is not claimed by signed-fixture tests.

The post-implementation [specification self-evaluation](eval-reports/eval-report-2026-11-16-1732.md)
records 9 PASS / 0 WEAK / 0 FAIL using the skill's fallback checklist, because the project
checklist file is absent. It evaluates specification consistency separately from these executions.

## Acceptance-criterion evidence

Paths below are relative to the Pricing repository. The full lifecycle result above applies
to the named assertions; the table identifies evidence rather than substituting for execution.

| ACs | Implemented behavior and evidence |
| --- | --- |
| AC1.1 | PricingSecurityConfig/PricingJwtValidator enforce RS256, exact issuer/audience, JWT/Bearer types, identity/time/role shapes. PricingJwtValidatorTest and SecurityIT cover positive/negative signed requests. |
| AC1.2 | SecurityIT missing-claim, bad-signature, malformed/duplicate/query-only credential and anonymous-route tests assert generic 401 before repository/cache/Inventory access. |
| AC1.3 | PricingAuthorityConverter and PricingAuthorizationPolicy allow only own client roles and two approved human clients. SecurityIT tests independent permissions, foreign/realm/scope roles and machine overgrants. |
| AC1.4 | SecurityStartupIT starts actual listeners with unreachable providers and healthy probes. PricingSecurityConfigTest exercises lazy JWKS, cached keys, unknown-key failure, overlapping-key recovery and invalid settings; InventoryClientConfigurationValidatorTest covers required client settings and InventoryClientConfigurationIT verifies Boot registration binding and startup validation. |
| AC2.1, AC2.2 | SecurityIT covers all four customer reads, all staff mutations and read/list/manage independence, including the read-only batch POST. OpenApiIT retains seven operation IDs and descriptions. |
| AC2.3 | SecurityIT denies unsupported/unknown routes, HEAD/OPTIONS/PATCH, wrong listeners, unapproved clients and malformed denied writes before parsing. PricingIT's former unauthenticated/404/405 expectations were updated to the explicitly superseding policy. |
| AC2.4 | MethodSecurityIT exercises an actual non-web PricingService proxy. SecurityIT exercises actual PricingService and PricingCacheService proxies. Direct-new unit tests continue asserting business behavior separately. |
| AC3.1 | SecurityIT warms single/batch entries and rejects missing/reduced/overgranted identities at both proxies with no repository/Redis-template calls or single-cache lookup count change. |
| AC3.2 | Existing PricingCacheIT, PricingCacheUnavailableIT and PricingCacheStartupWithoutRedisIT retain exact keys/payloads, TTL, batch/missing/warming, fallback, staleness and eviction assertions with signed credentials. |
| AC3.3 | PricingCacheIT retains rollback/failed-commit and eviction order tests; InventoryOAuthIT checks failed acquisition leaves a warm entry and database unchanged. Cache advice is order 300, after preauthorization and before transaction advice. |
| AC3.4 | Local reads/list/replace/delete have no OAuth client dependency. Existing CRUD/cache tests and InventoryOAuthIT's token-timeout/local-read test exercise these boundaries; readiness still excludes identity/Inventory/Redis. |
| AC4.1 | InventoryOAuthIT verifies client_secret_basic, client_credentials, machine-only outbound Authorization and absence of forwarded X-User-Id. The existing HTTP service group is the only client receiving the OAuth interceptor. |
| AC4.2 | InventoryOAuthIT verifies sequential cross-user and no-request reuse, application principal storage and renewal on opposite sides of the explicit 30s expiry-skew boundary. |
| AC4.3 | InventoryOAuthIT verifies 401 without a challenge evicts, fails once and reacquires next time; 403 with insufficient_scope retains the token. Token errors are not retried or counted as Inventory circuit outcomes. |
| AC4.4 | InventoryOAuthIT table tests token 4xx/429/5xx/302, malformed/incomplete responses and timeout, plus downstream 401/403, with generic 502/503, no caller challenge or denied write. |
| AC4.5 | Dedicated client wiring disables redirects, bounds token/resource requests and keeps token storage in memory. InventoryOAuthIT checks redirect rejection, bounded timeout and telemetry; container smoke verifies file delivery with the production UID. |
| AC5.1, AC5.2 | SecurityIT and ObservabilityIT use both actual listeners to verify minimal probes/private metrics, wrong-listener denial and forwarding-header resistance. SecurityStartupIT proves identity/Inventory absence does not block startup/readiness. |
| AC5.3 | SecurityIT checks no security cookies, redirects or API CORS responses; explicit stateless chains disable Basic, form login, logout and request caching. HEAD/OPTIONS remain denied. |
| AC5.4 | SecurityIT checks exact native four-field metadata, root/trailing/nested/encoded resource URLs, query exclusion, invalid/duplicate bearer independence, JWKS outage and management/non-GET/unrelated denial. |
| AC6.1 | OpenApiIT uses explicit local/test profiles and the local Swagger config; SecurityIT denies default-disabled docs. application-local.yaml configures pricing-swagger, S256 PKCE, openid and disabled persistence without a secret. |
| AC6.2 | OpenApiIT asserts schemes, empty permission-scope alternatives, per-operation permission/caller descriptions and 401/403 responses while retaining existing schema and operation contracts. |
| AC6.3 | SecurityIT asserts exact safe filter denials and an actual method denial rendered through the same handler, instead of the broad advice converting it to 500. |
| AC6.4 | SecurityIT and InventoryOAuthIT capture security logs, spans and metric labels for synthetic provider/credential/identity/body markers. Security-specific labels are bounded; existing service/environment common tags are retained. Authentication exceptions omit requested serials and provider causes. |
| AC7.1 | Full Maven lifecycle above; unit, signed HTTP, actual proxy, PostgreSQL/Redis, provider cache/outage and regression suites run without Common. |
| AC7.2 | Basic isolated container smoke above; fresh host signing fixture, anonymous/authenticated read-only checks, denied writes, metadata, probes, unpublished management and UID checks. Intentional failure covers teardown. |
| AC7.3 | Pending external C1: actual Keycloak composites/scopes, real PKCE, actual Pricing-to-Inventory machine grants and provider interoperability. No local fixture result substitutes for it. |
| AC7.4 | This record separates local implementation, specification review, external Common and later integrated/production gates. |

## Configuration and implementation notes

Subject normalization was explicitly accepted on 2026-11-17. The current decoder uses Nimbus's
default claim normalization, including numeric `sub: 42` becoming decoded subject `"42"`.
Pricing requires a nonblank decoded subject, without an original-JSON subject-type guard.
SecurityIT separately asserts the decoded subject and successful signed HTTP access; direct
PricingJwtValidator tests still operate on already-decoded claim types. The decoder retains
the required-iat guard before default conversion can synthesize it from exp.
Audience collections now require every entry to satisfy the existing nonblank-string predicate.
The built-in JwtAudienceValidator still requires `pricing-api`; SecurityIT retains its signed
rejection assertion for `["pricing-api", ""]`.

Spring Boot creates the Inventory ClientRegistrationRepository from the existing YAML and
secret configuration and supplies the default InMemoryOAuth2AuthorizedClientService. The
explicit inventoryAuthorizedClients bean was removed; the manager and interceptor obtain
Boot's service by type. InventoryClientConfigurationValidator checks the resolved registration
and destination at startup; manual registration construction and repeated inbound JWKS
validation were removed. InventoryClientConfigurationIT verifies Boot binding, startup
validation and startup with an unreachable provider.
The local profile additionally imports `optional:configtree:./.secrets/ide/`, relative to the
application working directory. IDEA/host runs using that layout no longer require a
SPRING_CONFIG_IMPORT override; the base `/run/secrets/` import remains for containers.

Inventory resource transport is configured through
`spring.http.serviceclient.inventory` in application.yaml: 500ms connect timeout, 1500ms read
timeout and `redirects: dont-follow`. The OAuth group configurer no longer replaces Boot's
request factory, so property overrides control the actual resource transport. The separate
token HTTP client retains its explicit 2s connect/read limits and redirect blocking.

Spring's OAuth manager and in-memory authorized-client service own token caching/renewal. A
fixed registration/principal and group-specific interceptor prevent per-user machine caches and
token relay. The Inventory client's default request attributes set principal `pricing-service`
through RequestAttributePrincipalResolver.principal(String), and the interceptor resolves that
attribute with RequestAttributePrincipalResolver. No password-authentication token is used for
this local storage identity; the authorized-client key remains `(inventory, pricing-service)`.
A focused token-response converter and safe status/exception translation preserve
the 502/503 distinction without exporting provider-controlled text. Inventory 401 invalidation
uses the response status, including when WWW-Authenticate is absent; 403 never evicts.
Token-response conversion delegates standard access-token and token-type validation to Spring
before enforcing only the bearer-only and positive numeric-expiry policies. InventoryOAuthIT
also exercises blank tokens, DPoP responses and negative expiry, with no token caching or
Inventory call after rejection.

The cache advice precedence changes from HIGHEST_PRECEDENCE to 300 so preauthorization runs
first and cache eviction still follows a successful commit. No price schema, migration, DTO,
cache namespace or business transaction boundary changes. README documents file delivery,
UID-10001 ACLs, local Swagger and the exact canonical issuer/callback requirements.

## Coordinated cutover and Common C1 checklist

1. In a separately authorized Common update, create the pricing-api roles pricing:read/list/manage.
   Grant CUSTOMER read/list and STAFF read/list/manage independently. Limit pricing-access role
   mappings to held roles through pricing-swagger and rentflow-pkce-check. Apply/read-back and
   no-op reapply must preserve subjects, keys and credentials.
2. Keep pricing-service's audience exactly inventory-api and only inventory:read, with no human,
   administration, Inventory list/history/write or Reservation capability. Deliver only its own
   existing recipient secret to Pricing; never put it in images, argv, logs or checked-in YAML.
3. Configure the exact issuer, matching JWKS/token endpoints and fixed Inventory destination.
   Both host and container must reach the canonical issuer. Common's current callback remains
   http://localhost:8081/swagger-ui/oauth2-redirect.html and exact localhost:8081 origin. Import
   the protected config-tree credential and verify the recipient UID can read it.
4. Stop/drain old unsecured Pricing instances and replace them together with the prepared policy
   and configuration. Do not serve a mixed secured/unsecured fleet or add anonymous bypasses.
   There is no schema migration. Do not automatically replay an uncertain create; reconcile its
   existing price before retrying. Availability-sensitive deployed rollout needs its own release
   design rather than assuming the local sequential cutover is a rolling upgrade.
5. In Common's isolated realm, verify real browser PKCE through both approved clients, customer
   four-read/write-denial and staff CRUD, cached single/batch reads and actual Pricing image
   Client Credentials identity at Inventory. Exercise reuse/expiry, wrong audience, insufficient
   downstream permission, rejected credentials and provider outage with unchanged denied-write
   database/cache state. Restore fixture changes without changing real users or printing tokens.
6. Common base Compose changes require its complete combined smoke success. If unfinished
   Reservation blocks that gate, keep base Compose changes deferred and use private scoped test
   overrides; label Pricing evidence as scoped. Never weaken Inventory enforcement or describe
   scoped provider success as Combined container smoke verification passed.
7. Rotate via Common's explicit pricing-service rotation procedure and restart only Pricing to
   load the new file. Issued access tokens remain valid until their expiry. Account/role changes
   likewise retain the remaining five-minute lifetime plus up to 30s skew; no instant revocation
   or hot credential reload is claimed.

## Remaining external gates

Common C1 and its dated real-provider evidence remain pending. Reservation Phase 4, final
combined/operational acceptance in Phase 5, and production infrastructure hardening in Phase 7
also remain pending. HTTP security alone does not complete those gates. No Common source or
running realm is changed by this Pricing-scoped implementation.
