# Pricing HTTP security tasks

Status: Pricing T1–T3 implemented; Common C1 passed on 2026-11-17 and combined acceptance
passed on 2026-11-24. Pricing verification and Common review refreshed on 2026-11-25.
Redis ACL handoff T4 implemented and verified on 2026-11-30; acceptance is recorded below.
See [verification evidence](#verification-evidence) and [rollout/gaps](design.md#10-verification-common-handoff-and-rollout).

The user approved six policy decisions before these files were written and numeric subject
normalization on 2026-11-17. Each T task below is one safe commit; the Pricing implementation
request was received on 2026-11-16. Common completed C1 under its own request. Inbound enforcement
and outbound authentication form one secured cutover without an unsecured production interval.

Order: T1 -> T2 -> T3. C1 depends on T1 and T2 and can run alongside T3 under a separate Common
request. Pricing local acceptance requires T3; real-provider acceptance additionally requires C1.
Local success alone does not establish combined or production acceptance. Current completion
and remaining operational scope are recorded separately below and in `design.md` §10.

Every implementation task requires `mvn -B -ntp clean verify` with BUILD SUCCESS, without skip
flags. If Spotless fails, run mvn spotless:apply and rerun the full lifecycle. Runtime/container
changes also require scripts/container-smoke-test.sh with Container smoke verification passed.
These definitions of done remain the acceptance gates; documentation-only reviews do not claim
fresh container or provider executions.

## T1 — Secure Pricing inbound operations and Inventory lookup together

**Commit:** feat: secure pricing operations and authenticate inventory lookups

**Depends on:** This agreed specification and a Pricing-scoped implementation request.
Common's implemented machine contract is available; isolated tests do not require Common C1.

**Refs.** `requirements.md` AC1.1, AC1.2, AC1.3, AC1.4, AC2.1, AC2.2, AC2.3, AC2.4,
AC3.1, AC3.2, AC3.3, AC3.4, AC4.1, AC4.2, AC4.3, AC4.4, AC4.5, AC5.1, AC5.2, AC5.3,
AC5.4, AC6.3, AC6.4, AC7.1, AC7.2; `design.md` §1, §2, §3, §4, §5, §6, §7, §8, §10.

**Scope.** Add Boot-managed resource-server/client support; replace blanket Security bans with
the narrow layer rules, including Config-to-Converter. Implement the typed policy, JWT/role
conversion, listener-aware chains, method boundaries, safe responses/telemetry and application-
scoped outbound client. Move cache advice to order 300 without losing commit-aware eviction.
Wire file-based local credential delivery and explicit issuer settings. Keep docs disabled until
T2. Adapt full-stack tests and the basic container smoke in this commit so the secured stack has
valid isolated credentials and no broken verification path. Reuse test-process fixtures instead
of adding Compose service fixtures. No migrations or sibling-repository edits.

**DoD.**

- Signed HTTP tests accept the exact token contract and independently reject bad signature,
  unsupported algorithms, JOSE type omission/at+jwt, wrong payload type, issuer, audience,
  identity/timestamps and malformed own-role structure. Accept case-insensitive JWT header type,
  scalar/array audiences and still-unexpired old iat. Accept signed numeric `sub: 42` after
  Nimbus normalizes it to decoded subject `"42"`, while retaining missing/blank decoded-subject
  rejection and every other authentication/authorization check. Test 30s timestamp boundaries.
  Test absent, duplicate/combined/malformed and query/form-only credentials with the exact safe challenges.
  Authentication failures assert zero business/cache/database/token calls.
- Tests start with valid configuration and unreachable providers, and fail startup on every
  missing/invalid issuer, JWKS/token URL, client identity/grant/secret and destination setting.
  JWKS tests assert 2s connect/read settings, known cached-key acceptance during outage, bounded
  unknown-key rejection, overlapping-key refresh and recovery without a readiness dependency.
- Every matrix row has positive and negative HTTP cases using isolated signed tokens. Single-
  permission tests prove read/list/manage independence, all four CUSTOMER reads, STAFF writes,
  and batch POST read access. Unknown/realm/other-API/SCOPE_ authorities and unapproved azp,
  including overgranted machine and other-Swagger identities, cannot authorize requests.
  HEAD/OPTIONS/unmatched/wrong-listener routes fail closed. Forbidden writes with malformed
  bodies return 403 before validation; denied existing/missing serials produce the same 403.
- Actual PricingService and PricingCacheService proxies enforce method permissions in servlet
  and non-web contexts. Warm single/batch cache entries cannot bypass missing/reduced permission
  or caller checks; rejected calls assert no Redis/repository/token interactions. Existing
  direct-new unit tests retain their business assertions without pretending to test proxies.
- Cache integration tests preserve exact shared keys, typed positive-only values, TTL behavior,
  batch limits/deduplication/order/missing/warming, PostgreSQL fallback and Redis failure behavior.
  Tests prove method authorization precedes cache advice, cache advice wraps commit and eviction
  follows only success. Failed authorization, outbound auth/acquisition and commit preserve
  rows/cache values, while successful mutations preserve existing after-commit eviction.
- The real dedicated HTTP service client acquires as pricing-service using client_secret_basic;
  requests never relay human Authorization or X-User-* headers. Sequential users and no-request
  calls reuse the stable authorized client, renew with explicit 30s expiry skew, and require no
  servlet session/refresh token. Other HTTP clients receive no bearer token. Tests assert no
  automatic redirects and 2s token timeouts. The Inventory gateway remains usable without a human.
- Table-driven token tests cover rejection 4xx versus 429/5xx/transport, malformed/missing-token
  or expiry/type responses, redirect, outage and recovery. Each asserts exact generic 502/503,
  no caller challenge, no resource call on acquisition failure, and no same-request acquisition
  retry. Inventory 401 evicts even without a challenge, performs no immediate retry and renews
  on the next lookup; 403 retains the token and triggers no renewal. Both leave rows/cache
  unchanged and do not count as Inventory circuit failures.
- Resource resilience regressions retain Inventory 400/404 mappings, max-two-attempt transport/
  502/503/504 retry with existing jitter, no retry for other statuses, logical breaker behavior
  and open-circuit short-circuiting before token acquisition. Token failures are ignored by that
  breaker. Duplicate create still returns 409 before token access. Authorized local reads,
  list, replace and delete make no Inventory/token calls even during provider outage.
- Both actual listeners assert only the specified minimal probes/private metrics allowances,
  unchanged database readiness/liveness, host/forwarding spoof resistance and denied management
  business/docs/discovery. Application and management errors retain their distinct challenge
  rules. No authentication session/cookie/login redirect/Basic/form/CORS allowance appears.
- Metadata root/trailing/nested/encoded GET tests assert the exact four fields, native request-
  derived URL, trusted issuer and no query/scopes/credentials. Missing/valid/malformed/duplicate
  bearers give identical public metadata during JWKS outage and with docs disabled. Management,
  unrelated well-known and non-GET routes stay denied; probe invalid-token behavior stays intact.
- Filter and method denials return identical status/type/title/code/detail/media type and exact
  WWW-Authenticate despite hostile Accept. Advice does not turn method denials into 500. Captured
  response/log/exported-span/metric tests reject synthetic token/secret/subject/body markers,
  raw OAuth error bodies/causes and unbounded labels. Denial/outbound counters use only the
  categories specified by design, and tokens never enter Redis/PostgreSQL.
- Config-tree/Compose/IDE delivery documents nonsecret settings and reads a required file-backed
  secret without logging values. Smoke runs Pricing/PostgreSQL/Redis with a host signing runner
  and ephemeral credentials, asserts anonymous 401, customer list 200, authorized direct/cached
  missing 404, customer write denial, metadata, probes, private metrics and wrong-listener denial.
  No Inventory/Keycloak/token-server service is added, no Inventory-backed setup runs, tokens
  never appear in argv/logs and success/forced-failure cleanup affects only smoke resources.
- Existing pricing, creation, cache, migration, observability, architecture and OpenAPI business
  regression checks pass with intended credentials. The new architecture checks retain the
  existing package/layer/component rules and keep Security out of persistence/domain/DTO/util.
  Full mvn -B -ntp clean verify reports BUILD SUCCESS and the adapted basic container smoke
  reports Container smoke verification passed.

## T2 — Document permission contracts and enable local Swagger PKCE

**Commit:** docs: configure local pricing PKCE and document secured operations

**Depends on:** T1.

**Refs.** `requirements.md` AC6.1, AC6.2, AC7.1, AC7.2; `design.md` §3, §7, §8, §9, §10.

**DoD.**

- Running-server/OpenApiIT tests prove both generators are disabled by default, enabled only
  through the explicit local profile, and inaccessible on management. Local anonymous docs
  contain pricing-swagger, issuer-derived auth/token URLs, S256 PKCE, openid scope, disabled
  persistence and no client secret; supplied invalid bearer credentials are rejected.
- Every operation retains its operation ID/business schemas and documents its exact independent
  permission and approved callers in its @Operation description, including batch POST as read.
  Common OpenAPI customization declares bearer/OAuth2 alternatives with empty permission-scope
  lists and exact 401/403 ProblemResponse/challenge documentation. No operation-ID switch or
  runtime policy generated from documentation is introduced. Public docs never enable API access.
- README covers exact Common callback/origin, host mapping, file-based credential setup for
  Compose/IDE, no default secret, matrix, cache authorization/availability, 401/403 versus outbound
  502/503 and rotation/restart, linking detailed contracts such as the revocation window. Examples
  keep credentials out of source/argv/history and do not weaken grant types or Inventory policy.
- Full mvn -B -ntp clean verify reports BUILD SUCCESS. Local-profile/runtime additions are
  exercised by the isolated tests and the basic container smoke reports Container smoke
  verification passed with final configuration.

## T3 — Record Pricing acceptance and coordinated provider rollout

**Commit:** docs: record pricing security acceptance and provider handoff

**Depends on:** T1 and T2.

**Refs.** `requirements.md` AC7.1, AC7.2, AC7.3, AC7.4; `design.md` §2, §5, §10.

**DoD.**

- This task specification links every AC to actual assertions/results and records dated,
  unskipped unit/integration suite counts, full Maven BUILD SUCCESS and basic Container smoke
  verification passed in Verification evidence. Spec self-evaluation is separately recorded;
  no planned future behavior is presented as tested evidence.
- The cutover guide requires human-role provisioning and Pricing-only secret injection before
  using the new policy, replacement of unsecured instances, exact issuer consistency, credential
  rotation/restart and no automatic replay of uncertain creates. No database migration or mixed
  unsecured rollout is prescribed and Inventory enforcement stays intact.
- The design includes the C1 policy/grant/scope/mount/interoperability contract. External
  Common evidence is linked with dates and scope. Reservation/combined completion and remaining
  operational/production gates are recorded explicitly; local fixture success never substitutes
  for Common's Combined container smoke verification passed. README carries current setup and
  credential delivery instructions; no separate acceptance document is required.
- Final full mvn -B -ntp clean verify reports BUILD SUCCESS and final basic container smoke
  reports Container smoke verification passed, with dates and scope recorded. Run spec self-
  evaluation after any authorized changes to these three spec files.

## C1 — Apply Common policy and verify actual Pricing interoperability

**Commit (Common repository):** feat: provision pricing permissions and verify authenticated lookup

**Status:** Completed in Common on 2026-11-17; later combined acceptance passed on 2026-11-24.
See Verification evidence for the external results and `design.md` §10 for the inherited
Common Compose startup limitation.

**Depends on:** T1, T2 and a separate Common-scoped implementation request. Runtime/policy
changes in Common remain outside this documentation review.

**Refs.** `requirements.md` AC2.1, AC2.2, AC4.1, AC4.2, AC4.3, AC4.4, AC7.3, AC7.4;
`design.md` §3, §5, §6, §9, §10.

**DoD.**

- Common's declarative desired policy, independent expectations and shared contract add exactly
  the three Pricing client roles, CUSTOMER read/list and STAFF read/list/manage composites and
  constrained human pricing-access scope mappings. Both approved human clients expose only
  held roles. Update/apply/read-back and a no-op second apply preserve subjects/keys/secrets.
- pricing-service retains exactly inventory-api plus inventory:read, no human/administrative
  grants, and its own secret is mounted only into Pricing. Canonical issuer/token/JWKS settings
  match host/container access; callback/origin remains the exact registered Pricing URL.
- An isolated real Keycloak suite uses browser PKCE through both approved clients and actual
  Pricing/Inventory images. It verifies both customers' four reads/write denial, staff create/
  read/replace/delete, cached single/batch paths, and Pricing's machine identity on Inventory.
  Real token reuse/expiry, invalid credentials, wrong audience, insufficient Inventory permission
  and provider outage produce the agreed safe responses with unchanged denied-write rows/cache.
  Provider tokens stay in runner memory and fixtures restore only their own grant changes.
- Common records dated Pricing-scoped success and updates SECURITY_SPEC.md accordingly.
  Reservation workflows and operational/production gates remain pending until their own dated
  completion. Base Compose changes require Common's complete combined smoke success; otherwise
  use private test overrides and defer those changes. Scoped evidence never substitutes for
  combined acceptance or weakens Inventory enforcement.

## Acceptance-criteria traceability

| ACs | Design sections | Regression-sensitive task DoD | Implementation evidence |
| --- | --- | --- | --- |
| AC1.1, AC1.2 | §2, §7 | T1 signed token/resolver and exact denial assertions | PricingSecurityConfig/PricingJwtValidator enforce RS256, exact issuer/audience, JWT/Bearer types, identity/time/role shapes. PricingJwtValidatorTest and SecurityIT cover positive/negative requests; numeric raw-subject HTTP coverage is a current gap recorded below. SecurityIT missing-claim, bad-signature, malformed/duplicate/query-only credential and anonymous-route tests assert generic 401 before repository/cache/Inventory access. |
| AC1.3 | §2, §3 | T1 authority/caller and single-permission matrix assertions | PricingAuthorityConverter and PricingAuthorizationPolicy allow only own client roles and two approved human clients. SecurityIT tests independent permissions, foreign/realm/scope roles and machine overgrants. |
| AC1.4 | §2, §5, §10 | T1 configuration/startup/JWKS outage bounds and recovery | SecurityStartupIT starts actual listeners with unreachable providers and healthy probes. PricingSecurityConfigTest exercises lazy JWKS, cached keys, unknown-key failure, overlapping-key recovery and invalid settings; InventoryClientConfigurationValidatorTest covers required client settings and InventoryClientConfigurationIT verifies Boot registration binding and startup validation. |
| AC2.1, AC2.2, AC2.3 | §3, §8 | T1 complete independent-permission/route/caller matrix; C1 effective real grants | SecurityIT covers all four customer reads, all staff mutations and read/list/manage independence, including the read-only batch POST. OpenApiIT retains seven operation IDs and descriptions. SecurityIT denies unsupported/unknown routes, HEAD/OPTIONS/PATCH, wrong listeners, unapproved clients and malformed denied writes before parsing. PricingIT's former unauthenticated/404/405 expectations were updated to the explicitly superseding policy. |
| AC2.4 | §3, §4 | T1 actual servlet/non-web service proxies before data/token access | MethodSecurityIT exercises an actual non-web PricingService proxy. SecurityIT exercises actual PricingService and PricingCacheService proxies. Direct-new unit tests continue asserting business behavior separately. |
| AC3.1 | §4 | T1 warm-cache proxy denial with zero data interactions | SecurityIT warms single/batch entries and rejects missing/reduced/overgranted identities at both proxies with no repository/Redis-template calls or single-cache lookup count change. |
| AC3.2, AC3.3 | §4, §6 | T1 cache/regression/commit-order and failed-auth state preservation | Existing PricingCacheIT, PricingCacheUnavailableIT and PricingCacheStartupWithoutRedisIT retain exact keys/payloads, TTL, batch/missing/warming, fallback, staleness and eviction assertions with signed credentials. PricingCacheIT retains rollback/failed-commit and eviction order tests; InventoryOAuthIT checks failed acquisition leaves a warm entry and database unchanged. Cache advice is order 300, after preauthorization and before transaction advice. |
| AC3.4 | §4, §6 | T1 local operation independence during dependency outage | Local reads/list/replace/delete have no OAuth client dependency. Existing CRUD/cache tests and InventoryOAuthIT's token-timeout/local-read test exercise these boundaries; readiness still excludes identity/Inventory/Redis. |
| AC4.1, AC4.2 | §5 | T1 real HTTP client/principal/expiry tests; C1 real-provider calls | InventoryOAuthIT verifies client_secret_basic, client_credentials, machine-only outbound Authorization and absence of forwarded X-User-Id. The existing HTTP service group is the only client receiving the OAuth interceptor. InventoryOAuthIT verifies sequential cross-user and no-request reuse, application principal storage and renewal on opposite sides of the explicit 30s expiry-skew boundary. |
| AC4.3, AC4.4 | §5, §6 | T1 token error table and 401/403 eviction/retention tests; C1 provider failures | InventoryOAuthIT verifies 401 without a challenge evicts, fails once and reacquires next time; 403 with insufficient_scope retains the token. Token errors are not retried or counted as Inventory circuit outcomes. InventoryOAuthIT table tests token 4xx/429/5xx/302, malformed/incomplete responses and timeout, plus downstream 401/403, with generic 502/503, no caller challenge or denied write. |
| AC4.5 | §5, §6, §7 | T1 dedicated attachment, redirect/timeouts and storage/telemetry assertions | Dedicated client wiring disables redirects, bounds token/resource requests and keeps token storage in memory. InventoryOAuthIT checks redirect rejection, bounded timeout and telemetry; container smoke verifies file delivery with the production UID. |
| AC5.1, AC5.2, AC5.3 | §8 | T1 actual listener, spoofing, health and statelessness assertions | SecurityIT and ObservabilityIT use both actual listeners to verify minimal probes/private metrics, wrong-listener denial and forwarding-header resistance. SecurityStartupIT proves identity/Inventory absence does not block startup/readiness. SecurityIT checks no security cookies, redirects or API CORS responses; explicit stateless chains disable Basic, form login, logout and request caching. HEAD/OPTIONS remain denied. |
| AC5.4 | §8 | T1 exact public metadata/URL/bearer/outage/listener assertions | SecurityIT checks exact native four-field metadata, root/trailing/nested/encoded resource URLs, query exclusion, invalid/duplicate bearer independence, JWKS outage and management/non-GET/unrelated denial. |
| AC6.1, AC6.2 | §9 | T2 local/default docs, PKCE, operation and common-scheme assertions | OpenApiIT uses explicit local/test profiles and the local Swagger config; SecurityIT denies default-disabled docs. application-local.yaml configures pricing-swagger, S256 PKCE, openid and disabled persistence without a secret. OpenApiIT asserts schemes, empty permission-scope alternatives, per-operation permission/caller descriptions and 401/403 responses while retaining existing schema and operation contracts. |
| AC6.3, AC6.4 | §6, §7 | T1 filter/method error identity and synthetic leakage/bounded-counter assertions | SecurityIT asserts exact safe filter denials and an actual method denial rendered through the same handler, instead of the broad advice converting it to 500. SecurityIT and InventoryOAuthIT capture security logs, spans and metric labels for synthetic provider/credential/identity/body markers. Security-specific labels are bounded; existing service/environment common tags are retained. Authentication exceptions omit requested serials and provider causes. |
| AC7.1, AC7.2 | §10 | T1/T2 isolated verification and basic smoke; T3 final dated results | Full Maven lifecycle and basic container smoke recorded below; independent signed fixtures, actual proxies and PostgreSQL/Redis tests; cleanup verified on success and intentional failure. |
| AC7.3 | §10 | C1 real provider/grant/caller/workflow assertions; T3 explicit handoff status | Common SECURITY_SPEC.md §16: completed real Keycloak PKCE, effective human grants, actual Pricing-to-Inventory tokens, reuse/renewal, failures and state preservation. §17 records later combined acceptance. |
| AC7.4 | §10 | T3/C1 separated evidence and dated completion and remaining-gate assertions | Verification evidence below and design §10 separate local, provider, combined and spec review results, the inherited Common Compose gap and remaining operational/production gates. |

## Verification evidence

**Pricing execution.** Initial implementation passed the full lifecycle on 2026-11-16
(109 unit / 144 integration tests). After the final client/configuration refinements,
`mvn -B -ntp clean verify` passed on 2026-11-17 at 23:13:22 Europe/Warsaw (Java 25.0.2,
111 unit / 150 integration tests, zero failures/errors/skips, Spotless passed). The
2026-11-25 documentation review execution passed on **2026-11-25 at 14:31:52 Europe/Warsaw**:
**BUILD SUCCESS**, **111 unit tests + 150 integration tests = 261**, zero failures/errors/skips,
Spotless passed. The suite uses ephemeral signing/JWKS/token fixtures and isolated PostgreSQL/Redis,
not a developer Common realm.

The registration-refactor and subject-policy runs on 2026-11-16/17 initially failed because
`["pricing-api", ""]` was accepted. The audience-entry fix on 2026-11-17 restored BUILD SUCCESS;
the current suite retains that signed audience rejection. The historical signed numeric-subject
HTTP test passed on 2026-11-17; the current checkout only tests decoded subject `"42"` in
PricingJwtValidatorTest and no longer contains that HTTP test. Restoring signed numeric-subject
coverage remains a verification gap against T1's DoD; no new raw-subject restriction is proposed.
Boot registration/store, standard token conversion plus bearer/positive
expiry checks, YAML resource transport, request-attribute principal and optional IDE import
were subsequently verified by the final passing lifecycle. Their runtime contract lives in
`design.md` §2/§5; earlier failed runs do not represent a current acceptance failure.

**Pricing container execution before the Redis amendment.** The runtime/configuration change
passed the basic smoke on 2026-11-17 with POSTGRES_PORT=0, REDIS_PORT=0 and PRICING_PORT=0 after an occupied host Redis
port prevented the first attempt. It reported **Container smoke verification passed**, exited 0
and left no resources in either smoke project. Only Pricing/PostgreSQL/Redis ran as application
services, with a host signing fixture and Pricing UID 10001. The earlier intentional
PRICING_SMOKE_FAIL_AFTER_START=1 run exited 1 at its intended point and also cleaned up its
containers, volumes, networks, host process and temporary directory. This documentation-only
review did not rerun container smoke or modify developer infrastructure.

**Common execution records reviewed on 2026-11-25.** The following results belong to Common;
they were not rerun during this review:

- [Pricing C1, 2026-11-17](../../../rent-flow-common/SECURITY_SPEC.md#16-pricing-implementation-handoff-c1--2026-11-17):
  `KEYCLOAK_SMOKE_PORT=28180 KEYCLOAK_SMOKE_PKCE_PORT=28765 ./scripts/security-smoke-test.sh --pricing`
  exited successfully with **Keycloak foundation smoke verification passed** and
  **Pricing security interoperability verification passed**. Actual PKCE, human grants,
  Pricing/Inventory images, cache permissions, signed machine identity, token reuse/renewal,
  401/403 behavior, invalid credentials and provider outage/recovery passed. Denied calls
  preserved checked rows/cache; recipient mounts were isolated and cleanup preserved developer
  infrastructure. Policy read-back/no-op reapply preserved identities, signing keys and secrets.
- [Reservation C1 and combined acceptance, 2026-11-24](../../../rent-flow-common/SECURITY_SPEC.md#17-reservation-implementation-handoff-c1--2026-11-24):
  Common's full container smoke exited 0 with **Combined container smoke verification passed**,
  alongside foundation and Reservation interoperability success. It covered authenticated
  Reservation workflows, Pricing cache, persistence/recovery and observability with real tokens.
  That record contains the full port-isolated command and cleanup evidence. It supersedes the
  earlier Pricing-scoped record's pending Reservation/combined status.

**Current source review.** Common's declarative realm policy, independent verifier, Pricing
provider checks, observer, recipient delivery and Compose mounts were inspected. Independent
static assertions passed for the exact Pricing roles/composites, S256 public clients,
constrained human scope and lookup-only pricing-service audience/role. The inherited Common
Inventory startup dependency and missing signed numeric-subject regression remain the gaps
documented in `design.md` §10; broader signing-key operations, production hardening and Reservation's existing-data cutover
remain separately managed. No policy, runtime, secret value or running realm was changed.

**Specification review.** Dated consistency/traceability reviews are stored in
[eval-reports](eval-reports/). Their PASS counts describe the specifications, separately from
Maven/container/provider executions. Historical verdicts retain their original scope and dates;
current execution and external completion status are recorded here.

## T4 — Adopt Common's authenticated Redis cache

**Status:** Implemented and verified on 2026-11-30; full Maven and isolated container gates passed.

**Commit:** feat: authenticate pricing cache with Common Redis ACL

**Depends on:** T1–T3 and Common's completed Redis ACL/recipient provisioning (2026-11-30).
No live Common policy or credential change is included.

**Refs.** `requirements.md` AC3.1, AC3.2, AC5.2, AC8.1, AC8.2, AC8.3, AC8.4, AC8.5, AC8.6;
`design.md` §4, §8, §11.

**DoD.**

- Startup tests reject missing/blank/non-file credentials, wrong identity, credential overrides
  and Redis URLs with fixed errors and no secret output; valid private files start without Redis.
- Existing real Redis integration fixtures use the restricted ACL. Single and batch reads prove
  actual cache hits/repository avoidance, TTL and successful-commit eviction. Fixture admin
  inspection remains separate; anonymous/default/wrong-password and forbidden command/key tests
  fail without adding privileges to pricing-cache.
- Authentication/ACL failures preserve fallback, readiness and mutation responses while increasing
  error counters. Tests inspect sanitized logs for credential markers and recover actual cache
  use after reconnect; existing HTTP authorization-before-cache tests remain green.
- Standalone Compose mounts separate Common ACL/monitor/app recipients, uses authenticated Redis
  health and retains database-only application startup. The isolated smoke generates private
  credentials/ACL, verifies UID 10001 delivery and cleans up on success/failure.
- README contains concise host/container file setup. The two IDE symlinks resolve to Common's
  existing private files, the OAuth symlink is preserved and no actual credential is copied,
  printed, committed or rotated. No TLS configuration is introduced.
- `mvn -B -ntp clean verify` reports BUILD SUCCESS without skips; the basic container smoke reports
  Container smoke verification passed. Record dated results here and run spec self-evaluation.

| ACs | Design | Regression-sensitive evidence |
| --- | --- | --- |
| AC8.1 | §11 | T4 invalid file/configuration and safe startup tests |
| AC8.2 | §4, §11 | T4 restricted GET/MGET hits, TTL, eviction and independent admin inspection |
| AC8.3 | §11 | T4 auth/ACL fault fallback, counters and credential-marker diagnostics |
| AC8.4 | §8, §11 | T4 cold startup/readiness and reconnect recovery |
| AC8.5 | §11 | T4 recipient mounts, authenticated health, IDE links and isolated smoke |
| AC8.6 | §11 | T4 full unskipped Maven and container acceptance |

### T4 verification — 2026-11-30

`mvn -B -ntp clean verify` reported **BUILD SUCCESS** at **22:51:49 Europe/Warsaw** on Java
25.0.2: **115 unit tests + 155 integration tests = 270**, zero failures/errors/skips; Spotless
passed. Existing cache/security/observability suites now use the exact restricted application
ACL with separate test-only admin inspection. RedisAclIT additionally passed anonymous/default/
wrong-password and command/key denials, authentication/ACL fault fallback with unchanged
readiness/write responses, and real Redis stop/start recovery without resetting Pricing's
connection factory. Cache hits and repository avoidance prove recovery instead of a fallback 200.

The IDE username/password symlinks were created and checked against Common's Compose-selected
infrastructure directory; both targets remain private mode-0600 files. The existing OAuth link
was preserved. Metadata checks read no source credential contents, and no Common policy/runtime
or source credential was modified. Initial fixture failures were corrected by separating admin
cleanup, supplying credentials to restarted contexts, isolating non-Redis tests from localhost,
and preserving the restart test's endpoint; assertions and application ACL privileges were retained.

The basic container smoke ran with Java 25 and random PostgreSQL/Redis/Pricing ports and reported
**Container smoke verification passed**, exiting 0. Redis's monitor-authenticated health check,
Pricing's three read-only config-tree credential mounts, UID 10001, signed read/denial/probe
checks and private management assertions passed. Docker label read-back found no remaining
containers, volumes or networks for `rentflow-pricing-smoke-469877`. This used only disposable
fixture credentials and changed no developer infrastructure. Shell syntax, Markdown links,
Common ACL/fixture command parity and `git diff --check` passed.

The 2026-11-30 spec review for the Redis amendment recorded **9 PASS / 0 WEAK / 0 FAIL**.
