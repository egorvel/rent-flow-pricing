# Pricing HTTP security requirements

Status: Pricing implemented; Common's Pricing C1 passed on 2026-11-17 and combined acceptance
passed on 2026-11-24. Pricing verification and Common review refreshed on 2026-11-25.
Redis ACL handoff implemented and verified on 2026-11-30; see US8, `design.md` §11 and `tasks.md` T4.
See `tasks.md` Verification evidence and `design.md` §10 for the earlier HTTP review and remaining gaps.

## Context

Pricing secures its own API and authenticates its Inventory calls.
[Common's security contract](../../../rent-flow-common/SECURITY_SPEC.md) owns Keycloak,
issuer/audience definitions, identities and provider interoperability. Inventory already enforces
its [security policy](../../../rent-flow-inventory/.specs/security/design.md), including
Pricing's lookup-only machine permission. Before this feature, Pricing exposed seven
unauthenticated HTTP operations. Creation remains its only Inventory-dependent business operation.

This feature adopts inbound JWT authorization and outbound Client Credentials together. It
protects stored pricing data and privileged Inventory calls while retaining existing business,
transaction, cache and dependency-failure behavior except where this specification explicitly
supersedes it.

## User stories with acceptance criteria

### US1 — Authenticate against the shared access-token contract

As an API operator, I want Pricing to trust only the agreed issuer and access-token profile.

- **AC1.1 — Ubiquitous.** The Pricing service shall validate protected requests against the
  RS256 signature, required JOSE/payload types, exact issuer, `pricing-api` audience, identity,
  timestamp and own-role structure rules in `design.md` §2 before business processing, using
  a required nonblank decoded subject and accepting Nimbus's numeric-to-string subject
  normalization.
- **AC1.2 — Unwanted.** If a protected request has missing, duplicate, malformed, expired,
  unverifiable or incompatible credentials, then the Pricing service shall return the generic
  401 contract in `design.md` §7 without business, cache, database or outbound token access.
- **AC1.3 — Ubiquitous.** The Pricing service shall derive local permissions only from the
  approved `pricing-api` client roles and restrict business access to verified approved `azp`
  values; realm roles, OAuth scopes, other-resource roles and accidental machine overgrants
  shall not authorize a business operation.
- **AC1.4 — State-driven.** While issuer, JWKS and outbound client configuration is valid but
  Keycloak is unreachable, the Pricing service shall start without contacting Keycloak, accept
  verifiable tokens using unexpired cached keys, reject unavailable unknown keys within the
  configured fetch bounds, and fail startup for missing or invalid required settings instead.

### US2 — Separate pricing reads from administration

As a customer, I want authenticated pricing reads; as staff, I also need price administration.

- **AC2.1 — Event-driven.** When an approved human client presents the required permission,
  the Pricing service shall allow the three single/batch read routes with `pricing:read` and
  the paginated collection with `pricing:list`, independently of other permissions.
- **AC2.2 — Event-driven.** When an approved human client presents `pricing:manage`, the
  Pricing service shall allow create, replace and delete without requiring read/list, while
  rejecting these operations for callers holding only read/list permissions.
- **AC2.3 — Unwanted.** If a request uses an unapproved caller or a method/path outside the
  explicit application allowlist, then the Pricing service shall deny it before business
  processing, including HEAD, OPTIONS, wrong-listener paths and accidental machine overgrants.
- **AC2.4 — Event-driven.** When a protected public service method is invoked through its
  Spring proxy, the Pricing service shall enforce the same capability policy before data
  access, token acquisition or mutation, including invocations outside an HTTP request.

### US3 — Preserve cache behavior without caching authorization

As an operator, I want the optional cache to preserve availability without bypassing permissions.

- **AC3.1 — Unwanted.** If a caller lacks read permission or an approved identity, then the
  Pricing service shall reject single and batch cached reads before any Redis/database access,
  including warm-cache hits and direct calls to the proxied cache service.
- **AC3.2 — Ubiquitous.** The Pricing service shall preserve shared per-serial cache keys,
  positive-only values, TTL, batch validation/deduplication, all-or-nothing response behavior,
  PostgreSQL fallback and bounded staleness as specified in the existing pricing-cache feature.
- **AC3.3 — Unwanted.** If authorization, Inventory authentication, token acquisition or a
  database commit fails during a mutation, then the Pricing service shall preserve the price
  rows and cached values from that failed mutation; successful commits shall retain after-commit
  eviction and existing Redis-eviction failure behavior.
- **AC3.4 — State-driven.** While Inventory or its token endpoint is unavailable, the Pricing
  service shall continue authorized direct/cached/list reads and local replace/delete operations
  without acquiring an Inventory token, subject to their existing database/cache dependencies.

### US4 — Authenticate Inventory calls as Pricing

As Inventory's operator, I want Pricing to use only its dedicated lookup identity.

- **AC4.1 — Event-driven.** When creation requires an Inventory existence lookup, the Pricing
  service shall acquire and attach its own `pricing-service` Client Credentials access token
  through Spring OAuth2 Client on the dedicated Inventory HTTP client, without relaying the
  incoming bearer token or user-identity headers.
- **AC4.2 — Event-driven.** When sequential Inventory calls occur under different human
  callers or without a human request, the Pricing service shall reuse the application-scoped
  authorized client until its renewal boundary and obtain a new Client Credentials token on
  expiry without a human refresh-token or session dependency.
- **AC4.3 — Event-driven.** When Inventory returns 401, the Pricing service shall invalidate
  its cached machine authorized client, fail the current request without an immediate retry,
  and acquire a fresh token on the next lookup; Inventory 403 shall trigger neither renewal
  nor token eviction, and token-acquisition failures shall not be retried in the same request.
- **AC4.4 — Unwanted.** If outbound authentication or authorization fails, then the Pricing
  service shall return generic 502 for rejected credentials, invalid token responses and
  Inventory 401/403, or generic 503 for token-server transport failure, 429 or 5xx, without
  returning a caller-facing authentication challenge, saving pricing or using fallback data.
- **AC4.5 — Ubiquitous.** The Pricing service shall confine bearer attachment to its fixed
  Inventory destination, disable automatic redirects for resource and token requests, bound
  token requests, and keep credentials/tokens out of Redis, PostgreSQL and exported telemetry.

### US5 — Preserve operational access and public protocol metadata

As an operator, I want probes and private metrics to work independently of identity availability.

- **AC5.1 — Ubiquitous.** The Pricing service shall restrict probe and management access to
  the anonymous GET routes in `design.md` §8, classify the actual receiving listener
  independently of Host/forwarding headers, and deny business/docs access on management.
- **AC5.2 — Ubiquitous.** The Pricing service shall retain database-only dependency readiness,
  independent liveness and minimal health responses without adding Redis, Inventory or Keycloak
  as readiness contributors or required Compose startup dependencies.
- **AC5.3 — Ubiquitous.** The Pricing service shall use stateless header-bearer application
  authentication without login redirects, authentication cookies, sessions, HTTP Basic, form
  login or API CORS allowances, as defined in `design.md` §8.
- **AC5.4 — Event-driven.** When an application-listener GET matches Spring's protected-resource
  metadata endpoint, the Pricing service shall return the public four-field metadata document
  in `design.md` §8 independently of bearer headers, docs availability and provider availability,
  while denying management discovery and unrelated well-known routes.

### US6 — Make authorization usable and failures safe

As an API user, I want local PKCE exploration and predictable errors without credential leakage.

- **AC6.1 — Optional.** Where the explicit local profile enables Swagger/OpenAPI, the Pricing
  service shall expose anonymous documentation with the `pricing-swagger` public client,
  issuer-derived Code + S256 PKCE configuration and in-memory authorization; both documentation
  generators shall otherwise be disabled by default.
- **AC6.2 — Ubiquitous.** The Pricing service shall document both bearer and authorizationCode
  alternatives, each operation's exact permission/caller restriction, and 401/403 responses,
  retaining existing operation IDs, DTOs and authorized business responses.
- **AC6.3 — Event-driven.** When authentication or authorization is denied at the filter or
  method boundary, the Pricing service shall return the same sanitized Problem Details and
  challenge contract in `design.md` §7, without the exception advice converting denials to 500.
- **AC6.4 — Ubiquitous.** The Pricing service shall record denials and outbound security failures
  with bounded categories while excluding credentials, raw provider errors, identity/body
  markers and high-cardinality security labels from responses, logs and exported telemetry.

### US7 — Verify isolated behavior and coordinate provider acceptance

As a maintainer, I want repeatable local evidence and an explicit Common handoff.

- **AC7.1 — Event-driven.** When Pricing security is implemented, the Pricing verification
  suite shall exercise signed HTTP, actual service proxies, PostgreSQL/Redis, token/JWKS outage
  and renewal scenarios without a developer Common realm, and the full Maven lifecycle shall
  report `BUILD SUCCESS` without skipped checks.
- **AC7.2 — Event-driven.** When the Pricing container smoke runs after implementation, it
  shall start only Pricing's local PostgreSQL/Redis application stack, verify public probes and
  authenticated read-only/denied requests using an isolated signing fixture, and report
  `Container smoke verification passed` with cleanup of smoke-owned resources only.
- **AC7.3 — Event-driven.** When Common implements the Pricing handoff, its isolated provider
  suite shall verify the agreed human grants, real PKCE calls, Pricing-to-Inventory Client
  Credentials flow and denied-write state preservation without broadening machine privileges.
- **AC7.4 — Ubiquitous.** The Pricing specifications shall distinguish specification review,
  Pricing implementation acceptance and external Common evidence, and shall record the dated
  completion or remaining scope of Reservation workflows and integrated/production gates.

### US8 — Authenticate the optional Redis cache

As an operator, I want Pricing to use Common's restricted Redis identity without changing cache availability.

- **AC8.1 — Ubiquitous.** The Pricing service shall require nonblank file-backed Redis username
  and password, accept only the pricing-cache identity and reject credential overrides or Redis
  URLs that bypass that configuration, without exposing credential values in startup errors.
- **AC8.2 — Ubiquitous.** The Pricing service shall perform single/batch cache operations using
  Common's pricing-cache command/key allowlist, without requiring administrative credentials,
  key enumeration, scripting or broader permissions; existing TTL and mutation eviction behavior
  shall remain unchanged.
- **AC8.3 — Unwanted.** If Redis authentication, authorization or connectivity fails, then the
  Pricing service shall preserve PostgreSQL fallback and existing mutation behavior, increment
  cache error counters and emit sanitized diagnostics without credential-bearing exception text.
- **AC8.4 — Event-driven.** When valid file-backed credentials are configured but Redis is
  unreachable, the Pricing service shall start and retain database-only readiness, and recover
  cache use after Redis becomes available without restarting Pricing.
- **AC8.5 — Ubiquitous.** The Pricing standalone Compose stack shall disable unauthenticated Redis,
  mount Common's prepared ACL/health/client files for their own recipients and use authenticated
  health checks; IDE delivery shall add only Redis username/password symlinks beside the existing
  OAuth symlink, without modifying original credentials or the running Common stack.
- **AC8.6 — Event-driven.** When the Redis handoff is implemented, the Pricing verification suite
  shall prove actual restricted single/batch hits, ACL denials, fallback and recovery using
  isolated authenticated Redis fixtures, and the full Maven lifecycle and basic container smoke
  shall pass without developer credentials.

## Out of scope

- Common runtime/policy and running developer/production environment changes. Common completed
  its separately requested HTTP C1 and Redis ACL provisioning. The 2026-11-30 request authorizes
  Pricing's Redis handoff and local IDE symlinks; Common runtime/policy changes remain separate.
- New quote/calculation endpoints, customer-specific prices, customer mapping or ownership storage,
  idempotency ledgers, inbound machine callers and future Order registrations.
- User-token forwarding, token exchange, trusted `X-User-*` headers, a browser frontend/BFF,
  custom authentication filters or a shared Java security module.
- Immediate revocation/introspection, durable business auditing, new Kafka security, database hardening,
  Redis TLS and credential rotation, production TLS/proxy/identity operations and framework upgrades.
- Reworking existing cache consistency, transaction or Inventory resilience behavior beyond the
  security boundaries explicitly described in the design.

## Resolved questions

The first six decisions were approved on 2026-11-14; subject normalization was approved on
2026-11-17.

1. **Customer reads.** CUSTOMER can use all four read operations; STAFF also administers prices.
   Explicit independent role composites are specified in `design.md` §3.
2. **Permission granularity.** Use `pricing:read`, `pricing:list`, `pricing:manage`; the read-only
   batch POST requires read, not manage. See `design.md` §3.
3. **Inbound clients.** Initially admit only `pricing-swagger` and `rentflow-pkce-check`; add any
   machine caller through a later explicit contract. See `design.md` §3 and §10.
4. **Outbound failure mapping.** Credential/permission failures are generic 502; token-server
   outages are generic 503. Neither becomes the human caller's 401/403. See `design.md` §6.
5. **Downstream 401 recovery.** Invalidate the cached machine token and fail this request; acquire
   again on the next lookup. A downstream 403 does not renew. See `design.md` §5 and §6.
6. **Documentation exposure.** Anonymous docs are local-profile-only with PKCE; all business
   endpoints remain protected. Preserve Inventory's operational and metadata conventions.
   See `design.md` §8 and §9.
7. **Subject normalization.** Validate the nonblank decoded `sub` rather than enforcing its
   original JSON type. A signed token containing numeric `sub: 42` is accepted as subject
   `"42"` when all other token and authorization checks pass. See `design.md` §2 and the
   signed-token acceptance assertions in `tasks.md` T1.

8. **Redis handoff.** Adopt Common's pricing-cache identity, authentication-only config-tree
   files and ACL policy. File validation must not contact Redis; existing fallback/readiness
   behavior remains. See `design.md` §11 and `tasks.md` T4. No Redis TLS or live policy update
   is authorized by this Pricing request.
