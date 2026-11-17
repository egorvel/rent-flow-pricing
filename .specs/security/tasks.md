# Pricing HTTP security tasks

Status: Pricing T1–T3 implemented and locally verified on 2026-11-16; Common C1 pending.
Dated evidence and cutover guidance: [implementation acceptance](implementation-acceptance.md).

The user approved six policy decisions before these files were written. Each T task below is
one safe commit; the Pricing implementation request was received on 2026-11-16.
C1 belongs to a separate Common request. Inbound enforcement and outbound authentication are
one secured cutover, as required by the global Phase 3 plan. Do not land a dependency-only or
unsecured intermediate production state.

Order: T1 -> T2 -> T3. C1 depends on T1 and T2 and can run alongside T3 after a separate Common
request. Pricing local acceptance requires T3; real-provider/deployment acceptance additionally
requires C1. A pending C1 does not prevent isolated Pricing verification, and local success does
not imply Common combined acceptance or completion of Reservation/production phases.

Every implementation task requires `mvn -B -ntp clean verify` with BUILD SUCCESS, without skip
flags. If Spotless fails, run mvn spotless:apply and rerun the full lifecycle. Runtime/container
changes also require scripts/container-smoke-test.sh with Container smoke verification passed.
These definitions of done remain the acceptance gates. Actual dated Pricing results and the
pending external Common gate are recorded in implementation-acceptance.md.

## T1 — Secure Pricing inbound operations and Inventory lookup together

**Commit:** feat: secure pricing operations and authenticate inventory lookups

**Depends on:** This agreed specification and a Pricing-scoped implementation request.
Common's implemented machine contract is available; isolated tests do not depend on future C1.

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
  502/503, rotation/restart and the remaining-lifetime-plus-skew revocation window. Examples
  keep credentials out of source/argv/history and do not weaken grant types or Inventory policy.
- Full mvn -B -ntp clean verify reports BUILD SUCCESS. Local-profile/runtime additions are
  exercised by the isolated tests and the basic container smoke reports Container smoke
  verification passed with final configuration.

## T3 — Record Pricing acceptance and coordinated provider rollout

**Commit:** docs: record pricing security acceptance and provider handoff

**Depends on:** T1 and T2.

**Refs.** `requirements.md` AC7.1, AC7.2, AC7.3, AC7.4; `design.md` §2, §5, §10.

**DoD.**

- A dated implementation-acceptance.md links every AC to actual assertions/results, states the
  unskipped unit/integration suite counts and records full Maven BUILD SUCCESS and basic
  Container smoke verification passed. Spec self-evaluation is separately recorded; no planned
  future behavior is presented as tested evidence.
- The cutover guide requires human-role provisioning and Pricing-only secret injection before
  using the new policy, replacement of unsecured instances, exact issuer consistency, credential
  rotation/restart and no automatic replay of uncertain creates. No database migration or mixed
  unsecured rollout is prescribed and Inventory enforcement stays intact.
- The guide includes the exact C1 policy/grant/scope/mount/interoperability checklist from the
  design. External Common evidence is linked if available or explicitly pending. Reservation
  workflows, Phase 5 integrated operations and Phase 7 production hardening remain named pending
  gates. Local success never claims Combined container smoke verification passed.
- Final full mvn -B -ntp clean verify reports BUILD SUCCESS and final basic container smoke
  reports Container smoke verification passed, with dates and scope recorded. Run spec self-
  evaluation after any authorized changes to these three spec files.

## C1 — Apply Common policy and verify actual Pricing interoperability

**Commit (Common repository):** feat: provision pricing permissions and verify authenticated lookup

**Depends on:** T1, T2 and a separate Common-scoped implementation request. This external task
does not authorize sibling edits in the current planning request.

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
- Common records dated Pricing-scoped success and updates SECURITY_SPEC.md accordingly, while
  Reservation application workflows and later Phase 5/7 gates remain explicitly pending. Base
  Compose changes require Common's complete combined smoke success; otherwise use private test
  overrides and defer those changes. Scoped evidence never substitutes for final combined
  acceptance or weakens Inventory enforcement.

## Acceptance-criteria traceability

| ACs | Design sections | Regression-sensitive task DoD |
| --- | --- | --- |
| AC1.1, AC1.2 | §2, §7 | T1 signed token/resolver and exact denial assertions |
| AC1.3 | §2, §3 | T1 authority/caller and single-permission matrix assertions |
| AC1.4 | §2, §5, §10 | T1 configuration/startup/JWKS outage bounds and recovery |
| AC2.1, AC2.2, AC2.3 | §3, §8 | T1 complete independent-permission/route/caller matrix; C1 effective real grants |
| AC2.4 | §3, §4 | T1 actual servlet/non-web service proxies before data/token access |
| AC3.1 | §4 | T1 warm-cache proxy denial with zero data interactions |
| AC3.2, AC3.3 | §4, §6 | T1 cache/regression/commit-order and failed-auth state preservation |
| AC3.4 | §4, §6 | T1 local operation independence during dependency outage |
| AC4.1, AC4.2 | §5 | T1 real HTTP client/principal/expiry tests; C1 real-provider calls |
| AC4.3, AC4.4 | §5, §6 | T1 token error table and 401/403 eviction/retention tests; C1 provider failures |
| AC4.5 | §5, §6, §7 | T1 dedicated attachment, redirect/timeouts and storage/telemetry assertions |
| AC5.1, AC5.2, AC5.3 | §8 | T1 actual listener, spoofing, health and statelessness assertions |
| AC5.4 | §8 | T1 exact public metadata/URL/bearer/outage/listener assertions |
| AC6.1, AC6.2 | §9 | T2 local/default docs, PKCE, operation and common-scheme assertions |
| AC6.3, AC6.4 | §6, §7 | T1 filter/method error identity and synthetic leakage/bounded-counter assertions |
| AC7.1, AC7.2 | §10 | T1/T2 isolated verification and basic smoke; T3 final dated results |
| AC7.3 | §10 | C1 real provider/grant/caller/workflow assertions; T3 explicit handoff status |
| AC7.4 | §10 | T3/C1 separated evidence and named pending-gate assertions |
