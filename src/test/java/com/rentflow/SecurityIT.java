package com.rentflow;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;

import com.nimbusds.jose.JWSAlgorithm;
import com.rentflow.converter.PricingAuthorityConverter;
import com.rentflow.model.Pricing;
import com.rentflow.model.PricingCacheEntry;
import com.rentflow.repository.PricingRepository;
import com.rentflow.service.InventoryGateway;
import com.rentflow.service.PricingCacheService;
import com.rentflow.service.PricingService;
import com.rentflow.support.EcsLogCapture;
import com.rentflow.support.PostgresIntegrationTest;
import com.rentflow.support.SignedJwtFixture;

import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMetrics
class SecurityIT extends PostgresIntegrationTest {
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.10.2-alpine").withExposedPorts(6379);

    private static final SignedJwtFixture TOKENS = SignedJwtFixture.SHARED;
    private static final String PATH = "/api/v1/pricing";
    private static final String BODY = """
            {"serialNumber":"SECURITY-ITEM","price":100,"weekendRate":1,
             "longRentalCondition":7,"longRentalDiscount":0.1,"deposit":200}
            """;

    @Autowired
    Environment environment;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    PricingService pricing;

    @Autowired
    PricingCacheService cached;

    @Autowired
    CacheManager caches;

    @Autowired
    MeterRegistry metrics;

    @MockitoSpyBean
    PricingRepository repository;

    @MockitoSpyBean(name = "pricingCacheRedisTemplate")
    RedisTemplate<String, PricingCacheEntry> redis;

    @MockitoBean
    InventoryGateway inventory;

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry properties) {
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @BeforeEach
    void prepare() {
        repository.deleteAllInBatch();
        caches.getCache(PricingCacheService.CACHE_NAME).clear();
        when(inventory.exists(anyString())).thenReturn(true);
        clearInvocations(repository, inventory, redis);
    }

    @Test
    void enforcesEveryHumanReadAndWriteAndRejectsMalformedDeniedBodiesBeforeParsing() throws Exception {
        String staff = TOKENS.staff();
        String customer = token(SignedJwtFixture.CUSTOMER);
        assertThat(call("POST", PATH, BODY, staff).statusCode()).isEqualTo(201);
        for (String target : List.of(PATH, PATH + "/SECURITY-ITEM", PATH + "/SECURITY-ITEM/cached")) {
            assertThat(call("GET", target, null, customer).statusCode()).isEqualTo(200);
        }
        assertThat(call("POST", PATH + "/batch/cached", "[\"SECURITY-ITEM\"]", customer)
                        .statusCode())
                .isEqualTo(200);
        for (String method : List.of("POST", "PUT", "DELETE")) {
            String target = method.equals("POST") ? PATH : PATH + "/SECURITY-ITEM";
            assertDenial(call(method, target, "{", customer), 403);
        }
        assertThat(repository.findById("SECURITY-ITEM").orElseThrow().getPrice())
                .isEqualByComparingTo("100");
        assertThat(call("PUT", PATH + "/SECURITY-ITEM", BODY.replace("100", "150"), staff)
                        .statusCode())
                .isEqualTo(200);
        assertThat(call("DELETE", PATH + "/SECURITY-ITEM", null, staff).statusCode())
                .isEqualTo(204);
    }

    @Test
    void keepsReadListAndManageIndependentAndRequiresAnApprovedCallingClient() throws Exception {
        String read = token(List.of("pricing:read"));
        String list = token(List.of("pricing:list"));
        String manage = token(List.of("pricing:manage"));
        assertThat(call("GET", PATH, null, list).statusCode()).isEqualTo(200);
        assertDenial(call("GET", PATH, null, read), 403);
        assertThat(call("GET", PATH + "/ABSENT", null, read).statusCode()).isEqualTo(404);
        assertDenial(call("GET", PATH + "/ABSENT", null, list), 403);
        assertThat(call("POST", PATH + "/batch/cached", "[\"ABSENT\"]", read).statusCode())
                .isEqualTo(404);
        assertDenial(call("POST", PATH, BODY, read), 403);
        assertThat(call("POST", PATH, BODY, manage).statusCode()).isEqualTo(201);
        assertDenial(call("GET", PATH, null, manage), 403);
        assertDenial(call("GET", PATH + "/SECURITY-ITEM", null, manage), 403);
        assertThat(call(
                                "GET",
                                PATH,
                                null,
                                TOKENS.token("other-subject", "rentflow-pkce-check", SignedJwtFixture.CUSTOMER))
                        .statusCode())
                .isEqualTo(200);
        for (String client : List.of("pricing-service", "reservation-service", "inventory-swagger", "unknown-client")) {
            String overgranted = TOKENS.token("machine", client, SignedJwtFixture.STAFF);
            assertDenial(call("GET", PATH, null, overgranted), 403);
            assertDenial(call("POST", PATH, "{", overgranted), 403);
        }
    }

    @Test
    void neverTreatsRealmOtherResourceUnknownRolesOrScopesAsPricingPermissions() throws Exception {
        Map<String, Object> claims = TOKENS.claims("subject", "pricing-swagger", List.of("unknown"));
        claims.put("realm_access", Map.of("roles", List.of("STAFF", "pricing:manage")));
        claims.put("scope", "pricing:read pricing:list pricing:manage");
        claims.put("resource_access", Map.of("inventory-api", Map.of("roles", SignedJwtFixture.STAFF)));
        assertDenial(call("GET", PATH, null, TOKENS.token(claims, JWSAlgorithm.RS256, "JWT")), 403);
        verifyNoInteractions(repository, inventory, redis);
    }

    @Test
    void deniesEveryBusinessRouteAnonymouslyAndDeniesUnsupportedRoutesAndMethods() throws Exception {
        for (String route : List.of(PATH, PATH + "/ABSENT", PATH + "/ABSENT/cached")) {
            assertDenial(call("GET", route, null, null), 401);
        }
        assertDenial(call("POST", PATH + "/batch/cached", "{", null), 401);
        for (String method : List.of("POST", "PUT", "DELETE")) {
            assertDenial(call(method, method.equals("POST") ? PATH : PATH + "/ABSENT", "{", null), 401);
        }
        for (String method : List.of("HEAD", "OPTIONS", "PATCH")) {
            HttpResponse<String> response = call(method, PATH, null, TOKENS.staff());
            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(response.headers().firstValue("WWW-Authenticate"))
                    .contains("Bearer error=\"insufficient_scope\"");
        }
        for (String path : List.of("/unknown", "/login", "/api/v1/token", "/actuator/prometheus", "/v3/api-docs")) {
            assertDenial(call("GET", path, null, null), 401);
            assertDenial(call("GET", path, null, TOKENS.staff()), 403);
        }
        verifyNoInteractions(repository, inventory, redis);
    }

    @ParameterizedTest
    @ValueSource(strings = {"iss", "aud", "sub", "azp", "iat", "exp", "typ"})
    void rejectsEveryMissingRequiredClaimBeforeBusinessAccess(String missing) throws Exception {
        Map<String, Object> claims = TOKENS.claims("subject", "pricing-swagger", SignedJwtFixture.STAFF);
        claims.remove(missing);
        assertInvalid(TOKENS.token(claims, JWSAlgorithm.RS256, "JWT"));
        verifyNoInteractions(repository, inventory, redis);
    }

    @Test
    void validatesSignaturesAlgorithmsTypesClaimShapesAndBothAudienceRepresentations() throws Exception {
        Map<String, Object> original = TOKENS.claims("subject", "pricing-swagger", SignedJwtFixture.STAFF);
        for (String type : List.of("JWT", "jwt", "jWt")) {
            assertThat(call("GET", PATH, null, TOKENS.token(original, JWSAlgorithm.RS256, type))
                            .statusCode())
                    .isEqualTo(200);
        }
        for (String type : new String[] {null, "", "at+jwt", "Bearer"}) {
            assertInvalid(TOKENS.token(original, JWSAlgorithm.RS256, type));
        }
        assertInvalid(TOKENS.token(original, JWSAlgorithm.RS384, "JWT"));
        try (SignedJwtFixture foreign = new SignedJwtFixture()) {
            assertInvalid(foreign.token(original, JWSAlgorithm.RS256, "JWT"));
        }
        List<Map.Entry<String, Object>> invalid = new ArrayList<>();
        invalid.add(Map.entry("iss", TOKENS.issuer() + "/"));
        invalid.add(Map.entry("aud", "inventory-api"));
        invalid.add(Map.entry("aud", List.of("pricing-api", 42)));
        invalid.add(Map.entry("aud", List.of("pricing-api", "")));
        invalid.add(Map.entry("azp", List.of("pricing-swagger")));
        invalid.add(Map.entry("iat", "1234"));
        invalid.add(Map.entry("exp", "1234"));
        invalid.add(Map.entry("nbf", "1234"));
        invalid.add(Map.entry("iat", Instant.now().plusSeconds(60).getEpochSecond()));
        invalid.add(Map.entry("exp", Instant.now().minusSeconds(60).getEpochSecond()));
        invalid.add(Map.entry("nbf", Instant.now().plusSeconds(60).getEpochSecond()));
        invalid.add(Map.entry("typ", "ID"));
        invalid.add(Map.entry("resource_access", "wrong"));
        invalid.add(Map.entry("resource_access", Map.of("pricing-api", "wrong")));
        invalid.add(Map.entry("resource_access", Map.of("pricing-api", Map.of("roles", List.of(42)))));
        for (Map.Entry<String, Object> entry : invalid) {
            Map<String, Object> changed = new LinkedHashMap<>(original);
            changed.put(entry.getKey(), entry.getValue());
            HttpResponse<String> rejected = call("GET", PATH, null, TOKENS.token(changed, JWSAlgorithm.RS256, "JWT"));
            assertThat(rejected.statusCode())
                    .as(
                            "invalid claim %s with type %s",
                            entry.getKey(), entry.getValue().getClass().getSimpleName())
                    .isEqualTo(401);
        }
        original.put("aud", "pricing-api");
        original.put("iat", Instant.now().minusSeconds(120).getEpochSecond());
        assertThat(call("GET", PATH, null, TOKENS.token(original, JWSAlgorithm.RS256, "JWT"))
                        .statusCode())
                .isEqualTo(200);
    }

    @Test
    void rejectsMalformedDuplicateAndQueryOrFormOnlyTokensWithExactSafeChallenges() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (String header : List.of("Basic abc", "Bearer", "Bearer abc, Bearer def", "Bearer invalid")) {
                HttpResponse<String> response = client.send(
                        HttpRequest.newBuilder(uri(PATH, false))
                                .header("Authorization", header)
                                .header("Accept", "text/plain")
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertDenial(response, 401);
                assertThat(response.headers().firstValue("WWW-Authenticate"))
                        .contains("Bearer error=\"invalid_token\"");
            }
            HttpResponse<String> duplicate = client.send(
                    HttpRequest.newBuilder(uri(PATH, false))
                            .header("Authorization", "Bearer " + TOKENS.staff())
                            .header("Authorization", "Bearer " + TOKENS.staff())
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertDenial(duplicate, 401);
        }
        HttpResponse<String> query = call("GET", PATH + "?access_token=" + TOKENS.staff(), null, null);
        assertDenial(query, 401);
        assertThat(query.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        verifyNoInteractions(repository, inventory, redis);
    }

    @Test
    void authorizesBothOuterAndCacheServiceProxiesBeforeWarmSingleOrBatchCacheAccess() {
        Pricing item = new Pricing(
                "SECURITY-ITEM",
                new BigDecimal("100"),
                BigDecimal.ONE,
                7,
                new BigDecimal("0.1"),
                new BigDecimal("200"));
        repository.saveAndFlush(item);
        pricing.getCached("SECURITY-ITEM");
        pricing.getCachedBatch(List.of("SECURITY-ITEM"));
        RedisCache cache = (RedisCache) caches.getCache(PricingCacheService.CACHE_NAME);
        long hits = cache.getStatistics().getGets();
        clearInvocations(repository, inventory, redis);
        for (String caller : List.of("pricing-swagger", "pricing-service")) {
            Map<String, Object> claims = TOKENS.claims(
                    "reduced-subject",
                    caller,
                    caller.equals("pricing-service") ? SignedJwtFixture.STAFF : List.of("pricing:manage"));
            claims.put("iat", Instant.now());
            claims.put("exp", Instant.now().plusSeconds(300));
            Jwt jwt = Jwt.withTokenValue("proxy-test")
                    .header("typ", "JWT")
                    .claims(values -> values.putAll(claims))
                    .build();
            SecurityContextHolder.getContext()
                    .setAuthentication(new JwtAuthenticationToken(jwt, new PricingAuthorityConverter().convert(jwt)));
            assertThatThrownBy(() -> pricing.getCached("SECURITY-ITEM")).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> pricing.getCachedBatch(List.of("SECURITY-ITEM")))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> cached.get("SECURITY-ITEM")).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> cached.getBatch(List.of("SECURITY-ITEM")))
                    .isInstanceOf(AccessDeniedException.class);
        }
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> cached.get("SECURITY-ITEM")).isInstanceOf(AccessDeniedException.class);
        assertThat(cache.getStatistics().getGets()).isEqualTo(hits);
        verifyNoInteractions(repository, inventory, redis);
    }

    @Test
    void isolatesActualListenersProbesAndMetadataWithoutTrustingForwardedHeaders() throws Exception {
        for (String probe : List.of("/livez", "/readyz")) {
            assertThat(call("GET", probe, null, null).body()).isEqualTo("{\"status\":\"UP\"}");
            assertInvalidAt(probe, "invalid");
        }
        for (String path : List.of(
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/health/readiness",
                "/actuator/prometheus")) {
            assertThat(send("GET", path, null, null, true).statusCode()).isEqualTo(200);
        }
        for (String path :
                List.of(PATH, "/v3/api-docs", "/actuator/env", "/actuator", "/.well-known/oauth-protected-resource")) {
            HttpResponse<String> response = send("GET", path, null, "invalid", true);
            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> spoofed = client.send(
                    HttpRequest.newBuilder(uri("/actuator/prometheus", false))
                            .header("X-Forwarded-Port", environment.getProperty("local.management.port"))
                            .header("X-Forwarded-Host", "127.0.0.1:" + environment.getProperty("local.management.port"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertDenial(spoofed, 401);
        }
        assertThat(environment.getProperty("management.endpoint.health.group.readiness.include"))
                .isEqualTo("readinessState,db");
    }

    @Test
    void metadataRemainsPublicWithNativeResourceUrlsAndAnyBearerHeaders() throws Exception {
        for (String suffix : List.of("", "/", "/api/v1/pricing", "/api%20path")) {
            String path = "/.well-known/oauth-protected-resource" + suffix;
            String expected = uri("", false).toString() + suffix;
            for (String token : new String[] {null, "malformed", TOKENS.staff()}) {
                HttpResponse<String> response = call("GET", path + "?ignored=marker", null, token);
                assertThat(response.statusCode()).isEqualTo(200);
                tools.jackson.databind.JsonNode metadata = mapper.readTree(response.body());
                assertThat(metadata.size()).isEqualTo(4);
                assertThat(metadata.path("resource").asString()).isEqualTo(expected);
                assertThat(metadata.path("authorization_servers").get(0).asString())
                        .isEqualTo(TOKENS.issuer());
                assertThat(metadata.path("bearer_methods_supported").get(0).asString())
                        .isEqualTo("header");
                assertThat(metadata.path("tls_client_certificate_bound_access_tokens")
                                .asBoolean())
                        .isFalse();
            }
        }
        int fetches = TOKENS.fetches();
        TOKENS.available(false);
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> duplicate = client.send(
                    HttpRequest.newBuilder(uri("/.well-known/oauth-protected-resource", false))
                            .header("Authorization", "Bearer malformed")
                            .header("Authorization", "Bearer malformed")
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(duplicate.statusCode()).isEqualTo(200);
            assertThat(mapper.readTree(duplicate.body()).size()).isEqualTo(4);
            assertThat(TOKENS.fetches()).isEqualTo(fetches);
        } finally {
            TOKENS.available(true);
        }
        assertDenial(call("POST", "/.well-known/oauth-protected-resource", null, null), 401);
        assertDenial(call("GET", "/.well-known/other", null, TOKENS.staff()), 403);
    }

    @Test
    void deniesWithoutCredentialIdentityOrBodyLeakageAndRecordsOnlyBoundedMetricTags() throws Exception {
        String marker = "synthetic-private-security-marker";
        Map<String, Object> claims = TOKENS.claims(marker, "pricing-swagger", List.of());
        String token = TOKENS.token(claims, JWSAlgorithm.RS256, "JWT");
        try (EcsLogCapture logs = new EcsLogCapture("com.rentflow.config.PricingSecurityResponses")) {
            HttpResponse<String> response = call("POST", PATH + "?private=" + marker, marker, token);
            assertDenial(response, 403);
            assertThat(response.body()).doesNotContain(marker, token);
            assertThat(logs.events()).isNotEmpty().allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain(marker, token);
                assertThat(event.getThrowableProxy()).isNull();
            });
        }
        metrics.getMeters().stream()
                .filter(meter -> meter.getId().getName().equals("pricing.security.denials"))
                .forEach(meter -> assertThat(meter.getId().getTags())
                        .extracting(io.micrometer.core.instrument.Tag::getKey)
                        .containsExactlyInAnyOrder("reason", "surface", "environment", "service"));
    }

    private String token(List<String> permissions) {
        return TOKENS.token("customer", "pricing-swagger", permissions);
    }

    @Test
    void translatesMethodDenialsThroughTheSameSecurityHandlerWithoutCatchAll500() throws Exception {
        when(inventory.exists("SECURITY-ITEM")).thenThrow(new AccessDeniedException("synthetic-denial-detail"));
        HttpResponse<String> denied = call("POST", PATH, BODY, TOKENS.staff());
        assertDenial(denied, 403);
        assertThat(denied.body()).doesNotContain("synthetic-denial-detail");
        assertThat(denied.headers().firstValue("WWW-Authenticate")).contains("Bearer error=\"insufficient_scope\"");
        assertThat(repository.count()).isZero();
    }

    private void assertInvalid(String token) throws Exception {
        assertInvalidAt(PATH, token);
    }

    private void assertInvalidAt(String path, String token) throws Exception {
        HttpResponse<String> response = call("GET", path, null, token);
        assertDenial(response, 401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer error=\"invalid_token\"");
    }

    private void assertDenial(HttpResponse<String> response, int status) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        tools.jackson.databind.JsonNode problem = mapper.readTree(response.body());
        assertThat(problem.path("code").asString())
                .isEqualTo(status == 401 ? "AUTHENTICATION_REQUIRED" : "ACCESS_DENIED");
        assertThat(problem.path("type").asString())
                .isEqualTo("urn:rentflow:problem:" + (status == 401 ? "authentication-required" : "access-denied"));
        assertThat(problem.path("title").asString())
                .isEqualTo(status == 401 ? "Authentication required" : "Access denied");
        assertThat(problem.path("detail").asString())
                .isEqualTo(
                        status == 401
                                ? "Valid bearer authentication is required."
                                : "This operation is not permitted.");
        assertThat(problem.has("violations")).isFalse();
        assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
        assertThat(response.headers().firstValue("Location")).isEmpty();
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    private HttpResponse<String> call(String method, String path, String body, String token) throws Exception {
        return send(method, path, body, token, false);
    }

    private HttpResponse<String> send(String method, String path, String body, String token, boolean management)
            throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest.Builder request =
                    HttpRequest.newBuilder(uri(path, management)).timeout(Duration.ofSeconds(8));
            if (token != null) request.header("Authorization", "Bearer " + token);
            if (body != null) request.header("Content-Type", "application/json");
            return client.send(
                    request.method(
                                    method,
                                    body == null
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    private URI uri(String path, boolean management) {
        return URI.create("http://127.0.0.1:"
                + environment.getProperty(management ? "local.management.port" : "local.server.port") + path);
    }
}
