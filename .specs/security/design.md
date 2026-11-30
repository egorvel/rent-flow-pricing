# Pricing HTTP security design

Status: Pricing implemented; Common Pricing C1 passed on 2026-11-17 and combined acceptance
passed on 2026-11-24. Reviewed on 2026-11-25; remaining operational gaps are listed in §10.
The 2026-11-30 Redis ACL amendment in §11 is implemented and verified; see T4's dated acceptance.
See [verification evidence](tasks.md#verification-evidence).

## 1. Scope, baseline and architecture

This implements `requirements.md` using the
[Common contract](../../../rent-flow-common/SECURITY_SPEC.md), following the current
[Inventory design](../../../rent-flow-inventory/.specs/security/design.md) and its config,
converter, method-policy and documentation patterns. The original planning request created these
specifications; the user authorized Pricing implementation on 2026-11-16. Common completed
its separately requested provider-policy work. The 2026-11-30 request adds the Redis ACL
handoff specified in §11; the earlier HTTP policy and evidence remain unchanged.

Baseline: Java 25, Spring Boot 4.1.0, Springdoc 3.0.3 and Resilience4j 2.4.0. The locally cached
Boot 4.1.0 BOM manages Spring Security 7.1.0. Retain Boot-managed versions and existing HTTP
service interfaces; no framework upgrade, independent Security pin, shared Java security module,
new production package or new persistence table is required.

During implementation add `spring-boot-starter-security-oauth2-resource-server`,
`spring-boot-starter-security-oauth2-client` and their Boot-managed test support as applicable.
Deliberately replace Maven/ArchUnit's blanket Security bans. Preserve package/layer/component
rules, with only Config-to-Converter added to Pricing's existing Config allowed layers for JWT
authority conversion, following Inventory. Restrict Security dependencies to config, converter,
controller and service; exclude model, repository, DTO and util. Services reference the policy
bean by annotation expression, without Java dependencies on config.

| Existing package | Responsibility after implementation |
| --- | --- |
| config | Pricing filter chains, JWT decoder/validation, safe security responses, plain PricingAuthorizationPolicy, unconditional method-security configuration, OAuth manager/token HTTP settings, dedicated Inventory HTTP-client wiring, local Swagger |
| converter | PricingAuthorityConverter maps the explicit own-resource permission allowlist |
| service | Existing PricingService/PricingCacheService gain capability annotations; RestInventoryService maps outbound OAuth failures using existing dependency exceptions |
| controller | Existing operations document permissions; exception advice lets AccessDeniedException reach the security response handler |
| model/repository/dto | Existing pricing/cache persistence and API models; no Security dependency or identity fields |

This feature supersedes earlier unauthenticated API access, blanket Security bans, default-public
docs, denied-route 404/405 expectations and cache advisor precedence only where stated here.
[Service skeleton](../service-skeleton/design.md), [price creation](../price-creation/design.md),
[pricing cache](../pricing-cache/design.md) and [observability](../observability/design.md)
remain authoritative for all other behavior. No Flyway migration or cache namespace change.

## 2. Inbound JWT validation and provider availability

Use Spring's OAuth2 Resource Server and Nimbus decoder, not a Keycloak adapter or custom
authentication filter. Accept exactly one Authorization bearer credential. Reject duplicate
headers, malformed syntax, combined credentials and incompatible types with generic 401.
Query/form token resolution remains disabled; query/form-only tokens are missing credentials
and get the bare Bearer challenge. An ignored query parameter never selects another identity.

| Check | Required policy |
| --- | --- |
| Signature | RS256 only, trusted JWKS; reject tampering, unsigned, HMAC and other algorithms |
| JOSE typ | Required nonblank JWT, ignoring case; reject absent/blank/at+jwt/other types |
| Payload typ | Exactly Bearer; reject ID/refresh token shapes |
| iss | Exact configured environment issuer, nonblank string |
| aud | Nonblank string or nonempty array of nonblank strings containing pricing-api |
| sub | Required nonblank decoded string; accept Nimbus's numeric-to-string normalization, including numeric 42 becoming "42" |
| azp | Required nonblank string; only approved client values authorize business access |
| iat and exp | Required numeric timestamps, exp later than iat; iat no later than now + 30s |
| Timestamp validation | Expiry and optional numeric nbf with exactly 30s skew; old iat alone does not expire an otherwise unexpired token |
| Own role structure | resource_access, pricing-api entry and roles, when present, must have object/object/array-of-strings shapes; absent roles means zero permissions |

Reuse Inventory's composition of JwtIssuerValidator, JwtAudienceValidator,
JwtTimestampValidator, required JwtTypeValidator("JWT") and narrow JwtClaimValidator predicates.
Do not use the type factory that permits a missing header or an issued-at validator that rejects
old but unexpired tokens. Check required raw iat before default conversion can synthesize it,
guard malformed claim types and normalize scalar aud safely. Preserve decoder signature policy
and framework timestamp invariants rather than duplicating them in custom parsers.

Subject validation applies after the supported decoder's claim conversion. Do not add an
original-JSON type guard for `sub`: Nimbus's conversion of a numeric subject to a string is
accepted compatibility behavior. A signed token containing `"sub": 42` may authenticate as
subject `"42"`; missing or blank decoded subjects remain invalid. Pricing has no subject-based
ownership rules, and permissions still require the approved `azp` and own-resource roles.
This Pricing-side tolerance does not change Common's issuer configuration or grant policy.
It does not relax audience validation: every audience entry must still be nonempty.

Only `pricing:read`, `pricing:list`, `pricing:manage` from
`resource_access["pricing-api"].roles` map to `PERM_` plus the exact role. Unknown string roles,
realm roles, other-resource roles and realm-management roles grant nothing. OAuth `SCOPE_`
authorities, if retained, never satisfy a PERM_ check. No permission comes directly from CUSTOMER,
STAFF, a username, email or request-supplied identity header.

Require explicit issuer-uri and jwk-set-uri. Require absolute URLs with a host, no userinfo,
query or fragment, no trailing issuer slash, and JWKS equal to issuer plus
`/protocol/openid-connect/certs`. Production settings require HTTPS; HTTP is allowed only in
explicit local/test profiles with the configured isolated topology. There is no default issuer,
alternate accepted issuer or authentication-disabled profile.

| Environment | Issuer |
| --- | --- |
| Local | http://auth.rentflow.test:8180/realms/rentflow-local |
| Common isolated smoke | http://auth.rentflow.test:18180/realms/rentflow-smoke, or Common's explicit matched port override |
| Pricing tests | Explicit ephemeral fixture issuer, isolated from developer identities |
| Deployed | Explicit environment-specific HTTPS issuer |

Construct the decoder from explicit JWKS without fetching discovery/keys at bean creation.
Use 2s connect and 2s read timeouts, no application JWKS retry loop and Spring's supported
in-memory key cache (five-minute default for the resolved decoder; verify against 7.1.0).
A cached known key works within cache lifetime during outage; an uncached/unknown kid fails
closed with sanitized 401 within the supported bounded fetch sequence. Do not extend stale keys.
Exercise overlapping keys, refresh and recovery with the signing fixture. Full real-provider
rotation remains Common's later operational gate.

Common issues 300s access tokens. Logout, disabling accounts and grant removal can leave issued
tokens valid for their remaining lifetime plus up to 30s skew; a newly reduced-permission token
is checked on every request. Keycloak availability is neither a health contributor nor a
Compose startup dependency. Valid configuration permits startup without provider access;
missing/invalid issuer, URLs, registration identity or secret fails startup without secret output.

## 3. Permission matrix and capability policy

Initially approve human callers only when verified azp equals `pricing-swagger` or
`rentflow-pkce-check`. All other clients are denied business operations even with accidental
Pricing roles/audience. In particular `pricing-service`, `reservation-service`, other Swagger
clients and future Order identities gain no inbound permission. No service-account subject
UUID is hardcoded. Common controls the grant types on the approved public clients.

| Common realm role | Explicit pricing-api client roles |
| --- | --- |
| CUSTOMER | pricing:read, pricing:list |
| STAFF | pricing:read, pricing:list, pricing:manage |

STAFF has its own explicit composite and does not depend on CUSTOMER membership.
Manage does not imply read/list, and read does not imply list. Pricing checks client roles and
caller class, not these realm role names. No ownership rule is needed because price records
are global catalogue data, with the same representation for every authorized reader.

| HTTP method and exact route shape | PricingService method | Permission |
| --- | --- | --- |
| GET /api/v1/pricing/{serialNumber} | get | pricing:read |
| GET /api/v1/pricing/{serialNumber}/cached | getCached | pricing:read |
| POST /api/v1/pricing/batch/cached | getCachedBatch | pricing:read |
| GET /api/v1/pricing | list | pricing:list |
| POST /api/v1/pricing | create | pricing:manage |
| PUT /api/v1/pricing/{serialNumber} | replace | pricing:manage |
| DELETE /api/v1/pricing/{serialNumber} | delete | pricing:manage |

Every row additionally requires an approved human caller. There is no anonymous price browsing
and no quote endpoint to authorize. The batch POST is a read despite its HTTP method. Keep
literal route precedence and valid serials such as batch/cached on their existing single-item
routes. Match the full path and method; HEAD, OPTIONS, unmatched methods/routes and wrong-listener
paths are denied. Anonymous protected/unmatched requests get 401; valid tokens without an allowed
operation get 403, including the same denial for existing and missing serials. Authorized mapped
requests retain existing validation, 404/409/415/422 and media-negotiation behavior.

Following Inventory, register the plain PricingAuthorizationPolicy in unconditional
PricingMethodSecurityConfig with @EnableMethodSecurity. Keep three typed predicates canRead,
canList, canManage, each with Authentication and annotation-facing overloads. No HTTP routing,
repository queries or token acquisition belongs in the policy. Bind Spring method/path matchers
directly to these predicates; @PreAuthorize annotations reference the same policy bean by name.
Authorize before MVC body parsing so denied malformed writes/batches do not reveal validation.

Annotate all seven public PricingService business methods, and PricingCacheService.get/getBatch
with canRead. Test actual proxies, including non-web contexts, rather than mistaking direct-new
unit tests for method-security evidence. Existing InventoryGateway/HTTP helpers are internal
dependency mechanisms, not public business entry points: they must acquire machine tokens
without requiring a human context, and expose no alternative HTTP operation.

## 4. Cache, transaction and authorization ordering

Do not cache authorization decisions or a principal-specific representation. Retain shared
`rentflow:pricing:v1:pricingBySerial::{serialNumber}` positive-only keys and existing typed
payloads, default one-hour TTL, non-renewing hits, batch 1–100 input validation, case-sensitive
deduplication, unspecified result order, warming/missing behavior and PostgreSQL fallback.
An authorization failure is never a cache miss and never enters PricingCacheErrorHandler.

Before this feature, the cache advisor used HIGHEST_PRECEDENCE, which could return a warm value
before @PreAuthorize on PricingCacheService.get ran. Change only its explicit order to 300, after the
standard @PreAuthorize advisor (200 in the resolved Security version) and before transaction
advice (LOWEST_PRECEDENCE). Retain default method-security/transaction ordering. Verify actual
advisor ordering with the resolved versions and behavior tests. This narrowly supersedes the
cache feature's numeric advisor-order choice while retaining its purpose: cache eviction after
successful commit. Outer PricingService read checks also precede all cache delegation.

```text
Read:    HTTP authorization -> method authorization -> cache -> database on miss
Mutation: HTTP authorization -> method authorization -> cache eviction advice
          -> transaction/work -> successful commit -> eviction -> response
```

For create, the repository saveAndFlush transaction still commits before method return; no
transaction spans the Inventory call. Replace/delete retain their existing service transactions.
Failed authorization, lookup/authentication or commit skips eviction and performs no business
mutation attributable to the failed call. Successful commits retain best-effort eviction,
including the documented bounded staleness on Redis failure/process loss/overlapping fills.
Do not fix those unrelated consistency limitations in this feature.

Both single and batch proxy paths must reject absent/insufficient/unapproved authentication
before Redis/database operations. Tests warm values, switch to a reduced-permission identity,
call both outer and cache-service proxies and assert denial with zero data-access interactions.
Check failed commit and failed outbound authentication leave warm values untouched, and that
successful commit still precedes eviction. Adapt existing cache-order assertions to verify the
required ordering and outcome rather than retaining an obsolete constant assertion.

Reads, listing, replace and delete do not call Inventory or acquire machine tokens. A Keycloak
outage can still prevent validating a new unknown signing key, but never imposes an additional
outbound token requirement on an already authenticated local operation.

## 5. Outbound OAuth client and configuration

Preserve InventoryHttpClient, @ImportHttpServices group `inventory`, InventoryGateway and the
existing dedicated Inventory base URL. Extend InventoryHttpClientConfig with Spring's supported
OAuth2ClientHttpRequestInterceptor and group-specific HTTP service customization. Do not attach
credentials to a global RestClient.Builder, JWKS client, token HTTP client or arbitrary destination.

| Setting | Required value/behavior |
| --- | --- |
| Registration ID | inventory |
| Client ID | pricing-service |
| Grant / authentication | client_credentials / client_secret_basic |
| Token URL | Exact configured issuer plus /protocol/openid-connect/token |
| Provider discovery | Not used for outbound registration; explicit token URL avoids startup network access |
| Requested scopes | No human/OpenID/permission scopes; Common's attached default machine scope supplies the contract |
| Expected issued audience / role | inventory-api only / inventory:read only, verified in Common and integration fixtures |
| Stable authorized-client principal | pricing-service, independent of the incoming human and request/session |
| Token store | InMemoryOAuth2AuthorizedClientService, per Pricing process |
| Manager | AuthorizedClientServiceOAuth2AuthorizedClientManager with only client_credentials provider |
| Renewal skew | Explicit 30s; renew when expired by the provider's now-plus-skew boundary |
| Token HTTP limits | 2s connect, 2s read, no redirects and no application retries |
| Inventory HTTP limits | Existing 500ms connect, 1500ms read, with redirects disabled |

Let Boot create ClientRegistrationRepository from the standard YAML and config-tree properties
and supply its default InMemoryOAuth2AuthorizedClientService. InventoryClientConfigurationValidator
checks the resolved registration and destination at startup; it does not rebuild the registration
or repeat inbound JWKS validation. Keep the application-scoped manager so lookup also works
outside servlet requests; configure its client-credentials provider with the injected UTC Clock
and 30s renewal skew. Delegate standard token-response conversion to Spring, then require bearer
token type and a positive numeric expires_in before caching the result.

Set the interceptor's registration to inventory. Set default Inventory request attributes with
RequestAttributePrincipalResolver.principal("pricing-service") and resolve them with
RequestAttributePrincipalResolver; the storage key remains (inventory, pricing-service), without
a password-authentication object or dependency on the incoming user. Configure resource transport
through spring.http.serviceclient.inventory in application.yaml (500ms connect, 1500ms read,
redirects: dont-follow); leave Boot's request factory intact. Token transport has its own 2s limits.
Reuse supported authorized-client storage, expiry renewal and error hooks; no custom token cache, JWT issuance,
refresh-token flow or scheduling thread. Sequential requests from distinct users and a background
lookup reuse one unexpired authorized client. Concurrent cache misses may acquire more than one
token; distributed locking and a single-acquisition guarantee are not required.

Register a failure handler using the application authorized-client service: any Inventory 401
invalidates (inventory, pricing-service), including responses without a usable challenge. The
current lookup fails; the next lookup acquires a token. A 403 does not evict/renew. Explicitly
test this distinction because supported default handlers can remove on insufficient_scope too.
Never automatically replay the outer create, and never retry a 401 after renewal in this request.

Require nonblank client ID/secret, the specified grant/authentication method, valid token URL
equal to the issuer-derived endpoint and a fixed Inventory base origin with no userinfo, query
or fragment. Local/test permits HTTP; deployed configuration requires HTTPS for bearer transport.
Follow no redirects for either token or resource requests; redirected 3xx responses fail safely.
No caller-controlled absolute URL or arbitrary host parameter is introduced.

Use standard Spring configuration names for resource-server issuer/JWKS and registration
`inventory`. Local documentation supplies nonsecret URL/client values but no fallback secret.
Use Spring config-tree file delivery. Common retains the host-owned mode-0600 source
`.secrets/security/pricing-service-client-secret` and prepares a separate UID-10001 mode-0400
`.secrets/security/runtime/pricing-recipient-secret` for containers. Bootstrap delivers this copy;
existing setups use `./scripts/local-keycloak.sh recipients apply`. Never add ACL/group access to
the original source. Mount only Pricing's recipient copy read-only as
`/run/secrets/spring.security.oauth2.client.registration.inventory.client-secret`; the base import
is `optional:configtree:/run/secrets/`. These paths assume Common's default security state directory.

For IDEA/host runs, the local profile additionally imports `optional:configtree:./.secrets/ide/`,
relative to the working directory. Use a user-owned 0700 directory containing a 0600 property file
or a symlink to Common's original protected source. The required secret still fails startup if
absent. Never put values into argv, committed YAML, shell history, image layers, diagnostic
configuration dumps or test reports.

Service-local Compose accepts PRICING_CLIENT_SECRET_FILE pointing to the container recipient
copy and explicit nonsecret issuer/JWKS/token settings. Common Compose already wires its own
recipient path and canonical URLs. Neither acquires tokens at startup. Smoke supplies temporary
credential/config files. Common's explicit rotate-client pricing-service procedure refreshes
only the affected recipient; force-recreate Pricing to load it. Already issued tokens remain
valid until expiry. No credential hot reload is promised.

## 6. Outbound failures and resilience

Preserve create order: inbound authorization, request validation, existing-price check, Inventory
lookup if needed, save/flush, successful-return eviction. A duplicate price remains 409 before
token acquisition. There is no token attempt for invalid/unauthorized input or unrelated reads.
Inventory 404 alone means missing equipment (existing 422); auth failures never mean false/404,
cached existence, public fallback, successful creation or a human-authentication failure.

Reuse InventoryServiceResponseException and InventoryServiceUnavailableException and the existing
502/503 ProblemResponse types. RestInventoryService must explicitly classify OAuth authorization
exceptions/token-client failures before its generic RuntimeException path. Token transport errors
must remain distinguishable from resource transport errors until mapped; do not let raw token
ResourceAccessException/HttpServerErrorException enter the Inventory retry loop.

| Failure | Pricing response | Same-request retry / token behavior |
| --- | --- | --- |
| Token endpoint rejects client/grant/scope, including invalid_client/unauthorized_client/invalid_scope and other 4xx except 429 | 502 INVENTORY_SERVICE_ERROR | None; no Inventory call |
| Token response malformed, missing token/expiry or unsupported token type; unexpected 3xx | 502 INVENTORY_SERVICE_ERROR | None; do not cache unusable token |
| Token endpoint timeout/connect/DNS/TLS failure, 429 or 5xx | 503 INVENTORY_SERVICE_UNAVAILABLE | None; no Inventory call |
| Inventory 401, including wrong audience/invalid/expired machine token | 502 INVENTORY_SERVICE_ERROR | Evict authorized client; next lookup reacquires |
| Inventory 403, including insufficient permission | 502 INVENTORY_SERVICE_ERROR | No eviction, renewal or retry |
| Inventory 400 / 404 | Existing 400 INVALID_INVENTORY_REFERENCE / 422 INVENTORY_ITEM_NOT_FOUND | Existing behavior; no retry |
| Inventory transport failure / 502, 503, 504 | Existing 503 INVENTORY_SERVICE_UNAVAILABLE | Existing maximum two attempts, 500ms wait with 0.2 jitter |
| Other Inventory 5xx / unexpected non-200 non-error status | Existing 503 / 502 respectively | Existing no-retry behavior |
| Open Inventory circuit | Existing 503 INVENTORY_SERVICE_UNAVAILABLE | No token or Inventory attempt |

502 detail remains “Inventory service returned an unexpected response.” and 503 detail remains
“Inventory service is temporarily unavailable.” Retain existing types/titles/codes and omit
WWW-Authenticate for these dependency failures. Do not expose which secret, token claim or
permission failed. No new public error code or business DTO is necessary.

Keep the existing Inventory retry/circuit structure for resource calls. Token-acquisition
exceptions and downstream 401/403 are not retryable and do not count as Inventory circuit
failures. Do not count token-server errors as successful Inventory calls either: ignore them
in that breaker, and observe them with bounded security/dependency categories. A fresh token
after expiry is acquisition, not an extra retry of a failed lookup. No new token-server circuit
breaker or generalized retry abstraction is introduced.

Catch/normalize provider failures without logging or exporting their raw messages, bodies,
headers or cause chains. Existing RestInventoryService.failed(), retry logging, observation.error
and HTTP-client instrumentation require focused review so OAuth exception contents cannot escape
through those paths. Record only safe exception/category data; never propagate raw provider
error text to the controller catch-all or trace exporter. Preserve existing nonsecurity resource
error observability where safe. This applies to invalid-client and deliberately hostile provider
response fixtures as well as happy-path tokens.

## 7. Inbound error contract and telemetry

Reuse ProblemResponse with application/problem+json; instance is the path without query, and
violations is absent. Match Inventory's contracts exactly:

| Status | type | title | code | detail |
| --- | --- | --- | --- | --- |
| 401 | urn:rentflow:problem:authentication-required | Authentication required | AUTHENTICATION_REQUIRED | Valid bearer authentication is required. |
| 403 | urn:rentflow:problem:access-denied | Access denied | ACCESS_DENIED | This operation is not permitted. |

Missing credentials: WWW-Authenticate: Bearer. Invalid/unverifiable/malformed/duplicate bearer
credentials: Bearer error="invalid_token". Valid-token permission/caller/route denials: Bearer
error="insufficient_scope". Omit error_description, scope and resource_metadata parameters;
permissions are API roles, not OAuth scopes. Security denials take precedence over Accept
negotiation and set no Location, Set-Cookie or business-response headers.

Use shared config-layer entry-point/access-denied handlers. Following Inventory's actual
implementation, ApiExceptionHandler explicitly rethrows AccessDeniedException so Spring's
ExceptionTranslationFilter renders method denials using the same handler. The broad Exception
handler must not turn them into 500 or log raw denial exceptions. No controller-to-config Java
dependency or parallel response abstraction is needed. Non-web service calls throw the relevant
Spring security exception instead of fabricating an HTTP response.

Record `pricing.security.denials` with only reason=authentication|authorization and
surface=application|management. Record `pricing.security.outbound.failures` with only
reason=credentials|token_response|token_unavailable|upstream_unauthenticated|upstream_forbidden
and dependency=inventory. Use these categories consistently for sanitized diagnostics, with
numeric status if applicable. Do not add principal/client/serial/kid/URI/query/token/error-text
labels or full stack traces to security diagnostics. Existing status/trace correlation remains.
These diagnostics follow existing log access/retention and are not a durable audit trail.

Suppress framework security observation details as Inventory does, retaining bounded counters
and existing HTTP/dependency metrics. Keep security/HTTP wire DEBUG/TRACE off in normal profiles.
Synthetic-marker tests inspect denial/dependency responses, captured ECS logs and exported
spans/metric labels for tokens, secrets, Authorization values, subjects and malicious provider
body markers. No bearer token is stored in Redis/PostgreSQL; machine tokens live only in process.

## 8. Filter chains, probes and protected-resource metadata

Use two explicit stateless chains, selected by actual request local listener port, following
Inventory. The management port stays 8086, loopback by default, unpublished on the host in
Compose (private container binding may remain 0.0.0.0). Ensure the chain applies to Boot's
separate management context; test real requests on both running ports. Host or forwarded
headers never change listener selection.

| Listener | Anonymous GET allowance |
| --- | --- |
| Application | /livez, /readyz; Spring protected-resource metadata; enabled local documentation only |
| Management | /actuator/health, /actuator/health/liveness, /actuator/health/readiness, /actuator/prometheus |

Deny all other management requests, including actuator discovery root, business, docs and
resource metadata. The private management chain never processes bearer credentials and returns
generic 403 without WWW-Authenticate regardless of supplied Authorization headers. This is
the explicit operational exception to the application 401/403/challenge rules.

Application wrong-listener requests follow normal deny-by-default authentication/authorization.
Public probes/local docs reject supplied invalid bearer credentials; anonymous access means no
credential is needed. Liveness remains livenessState-only; readiness remains readinessState+db.
Show neither health details nor components. Do not add dependency checks for identity, Inventory
or Redis, or Compose service_healthy dependencies for those services.

Disable form login, Basic, logout endpoints, remember-me, request cache and session SecurityContext
persistence; use STATELESS. Disable CSRF on the header-bearer application chain and read-only
private management chain. No cookie-authenticated state-changing operation exists. API CORS
stays disabled; same-origin local Swagger requires no API CORS allowance.

Retain Spring's OAuth2ProtectedResourceMetadataFilter without filter-list surgery or custom
controller/filter. Public application GETs at `/.well-known/oauth-protected-resource` and the
framework's path-suffixed variants are handled before bearer authentication. Missing, valid,
malformed and duplicate bearer headers all yield the same document, including during JWKS
outage or with docs off. No blanket /.well-known/** permit rule is added. Non-GET metadata
and unrelated well-known paths follow the normal denied-route policy.

Use supported customization only for the trusted issuer and certificate-bound-token flag.
The resolved framework response has exactly:

| Field | Value |
| --- | --- |
| resource | Spring's effective request-derived resource URL, preserving its native path/encoding/trailing-slash behavior and excluding query/fragment |
| authorization_servers | One-element array containing the exact configured issuer |
| bearer_methods_supported | ["header"] |
| tls_client_certificate_bound_access_tokens | false |

Do not advertise scopes_supported or secret/client/token data. The resource URL is distinct
from the `pricing-api` audience. No public-origin property, URL rewriter, discovery network
request or resource_metadata challenge parameter is introduced. Deployment owns Boot's standard
trusted proxy/forwarded-header configuration and HTTPS; do not enable forwarding globally here.

## 9. Swagger, OpenAPI and local operation

Disable both springdoc.api-docs.enabled and springdoc.swagger-ui.enabled by default. Only an
explicit local profile enables them and permits their application-listener GET paths:
/swagger-ui.html, /swagger-ui/**, /v3/api-docs, /v3/api-docs.yaml and
/v3/api-docs/swagger-config. No arbitrary webjars, management docs or business permit rule.
Deployed settings must not select local, and there is no security-disabled profile.

Declare an HTTP bearer JWT scheme and an OAuth2 authorizationCode scheme, offered as alternatives
on every business operation with empty permission-scope lists. The OAuth2 login scope is openid;
do not advertise pricing roles as OAuth scopes. Keep each permission/caller description on its
controller @Operation annotation, following Inventory's final pattern, rather than an operation-ID
switch or a new annotation/catalog abstraction. OpenApiConfig handles common schemes and
401/403 ProblemResponse plus WWW-Authenticate documentation. Preserve business descriptions,
operation IDs, validation, DTO schemas and existing authorized response statuses.

Swagger uses clientId=pricing-swagger, usePkceWithAuthorizationCodeGrant=true, scopes=openid,
persistAuthorization=false and no secret. Derive authorization/token endpoints from the trusted
issuer. Common already registers exactly http://localhost:8081/swagger-ui/oauth2-redirect.html
and web origin http://localhost:8081. Host/container URLs use the same canonical issuer; a port
or origin change requires an explicit Common registration update. No wildcard callbacks.

README keeps practical local/Compose/IDE setup, host mapping, credential delivery, rotation/restart
and response guidance concise, linking the detailed permission, cache and revocation contracts. Examples must read credentials
from protected files or memory and never print usable tokens/secrets or put them in command args.

## 10. Verification, Common handoff and rollout

Unit tests stay without Spring context and use existing JUnit/Mockito patterns. Add policy,
authority conversion, claim-shape and safe failure classification assertions. Keep direct-new
domain tests; add proxy tests separately. PostgreSQL 18.4 and Redis 8.10.2-alpine integration
tests retain the existing Testcontainers patterns and schema isolation.

Signed-token HTTP tests use an ephemeral RSA/JWKS fixture and a controllable token endpoint and
Inventory HTTP stub inside the test process, independent of Common. Those stubs are test
fixtures, never production/Compose services. Cover all JWT table rows, permission rows, allowed
single-permission tokens, overgrants, missing identity, denial-before-parsing/access, warm-cache
proxy denial, commit/eviction order, no-response state mutation, no user-token forwarding,
cross-principal reuse, expiry/30s renewal, no-request acquisition, token transport/malformed/error
mapping, no token retries, downstream 401 eviction versus 403 retention, redirect blocking and
ordinary resilience regressions. A stopped provider with known cached keys/tokens permits the
appropriate cached-key/cached-token operations; unknown keys/expired tokens fail closed, then
recover after restart. Test cold startup with valid configuration and unreachable providers.
Actual listener tests cover metadata variants, wrong ports, spoofed headers, health semantics,
statelessness, local/default docs and exact safe errors. Capture synthetic secrets/identity/body
markers in response/log/trace tests. Adapt existing full-stack tests to intended signed credentials
without bypassing enforcement or deleting prior assertions.

Keep the container smoke basic: Pricing, its local PostgreSQL and Redis, public probes and
authenticated read-only endpoints plus denial checks. Use a host-side test signing/JWKS runner
with fresh keys, private temporary token/credential files and a temporary Compose override that
connects Pricing to the runner through the host gateway under an explicit test issuer/profile.
The test profile permits local HTTP but never disables authentication, changes permissions or
enables docs. Reuse the test signing fixture; document its JDK 25 launch prerequisite. Do not
add Keycloak, Inventory, a token server or any service fixture to this repository's Compose stack.
The signing runner's token URL is configured but never called by read-only smoke assertions;
use an ephemeral non-production client secret to satisfy startup validation.

Smoke verifies anonymous 401, valid customer list, authorized missing direct/cached 404, denied
customer writes before body processing, metadata, minimal probes, wrong-listener denials and
private metrics. It does not seed via Inventory-backed creation or claim cross-service/PKCE
acceptance. Tokens are read through private curl config/header files, never bearer argv values.
Teardown removes only its project resources, host fixture process and private temp files on both
success and forced failure. Preserve the current smoke project isolation and success message.

Every implementation task must pass `mvn -B -ntp clean verify` with BUILD SUCCESS and no skip
flags; use mvn spotless:apply and rerun the full lifecycle if formatting fails. Container/runtime
changes also require the basic container smoke success. Markdown planning verification is
recorded separately and proves no future security behavior by itself.

Common's external task C1 in `tasks.md` is complete. Its
[Pricing handoff](../../../rent-flow-common/SECURITY_SPEC.md#16-pricing-implementation-handoff-c1--2026-11-17)
records actual Keycloak PKCE and Pricing/Inventory image verification on 2026-11-17:

- Exactly pricing:read/list/manage, explicit CUSTOMER read/list and STAFF read/list/manage,
  constrained pricing-access scope mappings and preserved identities/keys/credentials on apply.
- pricing-service remains exactly inventory-api/inventory:read, with only its own read-only
  config-tree credential and no relayed human bearer or X-User headers.
- Customer four-read/write-denial, staff CRUD, cached reads and reduced-permission warm-cache
  denials; cross-human machine token reuse and renewal at 30s skew.
- Wrong-audience Inventory 401 fails once/evicts/recovers on the next lookup; missing-role 403
  retains the token; invalid credentials give safe 502 and provider outage on renewal gives
  safe 503. Denied calls preserve PostgreSQL/Redis state and local reads/readiness remain usable.

That run was Pricing-scoped; it did not claim combined acceptance. Common's later
[Reservation handoff and combined acceptance](../../../rent-flow-common/SECURITY_SPEC.md#17-reservation-implementation-handoff-c1--2026-11-24)
records the successful complete combined smoke on 2026-11-24, including Reservation workflows,
Pricing cache, authenticated observability, recovery and retained-volume recreation. Common base
Compose now supplies canonical URLs and per-caller recipient mounts. These are dated Common
execution records reviewed against source; this documentation review does not rerun those suites.

**Review findings and remaining scope (2026-11-25).** Declarative Pricing roles/composites,
constrained PKCE scopes, machine grants, recipient preparation/mounts and real-provider assertions
match this contract. Common Compose still has a pre-existing Pricing-to-Inventory
`depends_on: condition: service_healthy` (present since 2026-09-15). It can block Compose from
starting Pricing while Inventory is unhealthy, although Pricing itself starts and serves local
operations without Inventory. Remove that orchestration dependency in a separate Common runtime
fix and pass Common's required full combined smoke. The service-local Compose has only the
database startup dependency. The availability intent in AC5.2 is unchanged; the inherited Common
dependency is an outstanding deployment limitation, not a new security regression.

The old evidence also named a signed numeric-subject acceptance test that is absent from the
current checkout. PricingJwtValidatorTest accepts decoded subject "42", but does not exercise
raw `sub: 42` through Nimbus and HTTP. Restore that focused signed-token regression to satisfy
T1's DoD; the accepted normalization policy in §2 remains unchanged. The passing current Maven
suite must not be presented as proof of that missing assertion.

Broader signing-key operational rotation and production hardening remain separate gates.
Reservation's existing-data V6 cutover remains separately managed in its own contract; successful
fresh-storage combined acceptance does not establish that migration's deployed-data safety.

Rollout remains coordinated: provision provider human grants before users use the policy and
inject Pricing's own credential and exact URLs before startup. No schema cutover is needed for
Pricing. Drain/replace old unsecured instances; do not serve a mixed secured/unsecured fleet.
An availability-sensitive deployment needs its own release design. Reconcile existing pricing
before retrying an uncertain create; there is no automatic replay or anonymous bypass. Rotate
through Common and recreate only Pricing to reload its credential. Issued JWTs retain their
remaining lifetime plus up to 30s skew; no immediate revocation or hot reload is claimed.
Dated local, provider, combined and specification results are kept separately in
[tasks.md](tasks.md#verification-evidence).

Technical references checked on 2026-11-14: [Spring authorized-client integration](https://docs.spring.io/spring-security/reference/servlet/oauth2/client/authorized-clients.html),
[application-scoped client manager](https://docs.spring.io/spring-security/reference/servlet/oauth2/client/core.html),
[resource-server JWT](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html),
and [method security](https://docs.spring.io/spring-security/reference/servlet/authorization/method-security.html).
These living pages currently display a newer 7.1 patch; verify APIs/ordering against the
Boot-managed 7.1.0 artifacts during implementation, without changing the dependency version.

## 11. Redis ACL handoff

The [Common Redis contract](../../../rent-flow-common/SECURITY_SPEC.md#20-infrastructure-phase-2-common-preparation-and-early-redis-enforcement--2026-11-30)
and [declarative ACL](../../../rent-flow-common/security/redis/policy.json) own provisioning.
This amendment supersedes unauthenticated Redis delivery in earlier cache/container guidance.
Redis remains plaintext TCP within the agreed local scope; no TLS files or trust configuration.

A config-layer startup validator uses Boot's DataRedisProperties and the effective property
sources to require pricing-cache plus a nonblank password from config-tree files. Missing/blank
values, another identity, overriding inline/environment credentials and a Redis URL fail with a
fixed sanitized error. No password is added to YAML or environment variables. Keep Boot's
Lettuce factory and its existing timeouts, lazy connection and reconnect behavior; validation
never connects to Redis. File ownership/privacy is supplied by the existing delivery tooling.

For IDEA, preserve the current OAuth symlink and add spring.data.redis.username/password links
to Common's private `.secrets/infrastructure/ide/pricing/` files. Resolve their paths without
reading/printing values or replacing existing unrelated files. Existing local config-tree import
loads all three files. Container delivery mounts only Common's UID-10001 runtime/pricing copies
at `/run/secrets/spring.data.redis.username` and `/run/secrets/spring.data.redis.password`.

Standalone Compose uses Common's prepared runtime/redis/users.acl and monitor.password files
for Redis, and the runtime/pricing credential files for Pricing. INFRASTRUCTURE_STATE_DIR selects
the prepared Common infrastructure directory (default sibling Common `.secrets/infrastructure`).
Redis starts with --aclfile; the authenticated monitor health script sends AUTH/PING via stdin,
never arguments/environment. No admin credential is mounted into Pricing or Redis. Preserve
loopback Redis publication and database-only Pricing startup dependency. Do not initialize,
rotate or apply policy to the developer's live Common stack as part of this task.

The application identity has only `rentflow:pricing:*` keys and Common's explicit GET/MGET,
expiring SET, DEL, connection setup/closure and INFO commands. Tests/maintenance use a separate
fixture admin connection for TTL/key inspection and cleanup; production code does not scan,
flush or run scripts. Keep the existing typed serializer, immediate cache writes and method
security ordering. Neither an HTTP 200 nor a PostgreSQL fallback proves Redis works: tests
must demonstrate real cache population/hits and repository avoidance for single and batch reads.

Authentication/ACL errors follow the existing cache error path: counters and rate-limited WARNs,
PostgreSQL fallback, unchanged write results and bounded staleness after failed eviction.
Sanitize security exception messages/causes in cache diagnostics rather than exporting Redis
responses. Preserve existing nonsecurity diagnostic behavior. Connection-level authentication
failures must remain visible as bounded categories without echoing credentials. Existing probe
responses hide details; Redis stays outside readiness/liveness.

Extend the existing real Redis fixtures with an ephemeral ACL and private config-tree files.
Every application context uses the restricted identity, including cold-start/unavailable cases.
Existing cache assertions use a distinct admin connection where inspection needs extra commands;
never broaden the application ACL to satisfy tests. Verify anonymous/default/wrong-password
rejection, other-key/command denial, genuine GET/MGET hits, TTL, mutation eviction, auth/ACL-error
fallback with counters/private diagnostics, and reconnect after recovery. Keep existing HTTP
warm-cache denial assertions. The basic container smoke supplies its own ACL and file recipients,
uses the production UID, checks authenticated Redis health and startup, and cleans up only its
own resources. Run full `mvn -B -ntp clean verify` and the basic container smoke before acceptance.
