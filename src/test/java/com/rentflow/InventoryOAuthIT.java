package com.rentflow;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;

import com.rentflow.model.PricingCacheEntry;
import com.rentflow.repository.PricingRepository;
import com.rentflow.service.InventoryGateway;
import com.rentflow.service.PricingCacheService;
import com.rentflow.support.EcsLogCapture;
import com.rentflow.support.PostgresIntegrationTest;
import com.rentflow.support.SignedJwtFixture;
import com.sun.net.httpserver.HttpServer;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMetrics
@AutoConfigureTracing
@Import(InventoryOAuthIT.Traces.class)
class InventoryOAuthIT extends PostgresIntegrationTest {
    private static final SignedJwtFixture IDENTITY = SignedJwtFixture.SHARED;
    private static final Queue<Integer> RESPONSES = new ConcurrentLinkedQueue<>();
    private static final Queue<String> BEARERS = new ConcurrentLinkedQueue<>();
    private static final Queue<String> USERS = new ConcurrentLinkedQueue<>();
    private static final HttpServer INVENTORY = inventory();
    private static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();
    private static final String MARKER = "synthetic-provider-secret-body-marker";

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.10.2-alpine").withExposedPorts(6379);

    @Autowired
    Environment environment;

    @Autowired
    PricingRepository repository;

    @Autowired
    OAuth2AuthorizedClientService clients;

    @Autowired
    InventoryGateway gateway;

    @Autowired
    CircuitBreakerRegistry breakers;

    @Autowired
    CacheManager caches;

    @Autowired
    MeterRegistry metrics;

    @Autowired
    SdkTracerProvider tracing;

    @MockitoBean(name = "securityClock")
    Clock clock;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", IDENTITY::issuer);
        properties.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDENTITY::jwks);
        properties.add("spring.security.oauth2.client.provider.keycloak.token-uri", IDENTITY::tokenUri);
        properties.add(
                "spring.http.serviceclient.inventory.base-url",
                () -> "http://127.0.0.1:" + INVENTORY.getAddress().getPort());
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @BeforeEach
    void reset() {
        when(clock.instant()).thenReturn(Instant.now());
        repository.deleteAllInBatch();
        caches.getCache(PricingCacheService.CACHE_NAME).clear();
        clients.removeAuthorizedClient("inventory", "pricing-service");
        breakers.circuitBreaker("inventory").reset();
        RESPONSES.clear();
        BEARERS.clear();
        USERS.clear();
        IDENTITY.resetTokenRequests();
        tracing.forceFlush().join(5, java.util.concurrent.TimeUnit.SECONDS);
        SPANS.reset();
    }

    @AfterAll
    static void close() {
        INVENTORY.stop(0);
        IDENTITY.resetTokenRequests();
    }

    @Test
    void reusesApplicationTokenAcrossHumanSubjectsAndWithoutAnyRequestThenRenewsAtThirtySecondBoundary()
            throws Exception {
        assertThat(create("OAUTH-A", "human-a").statusCode()).isEqualTo(201);
        assertThat(create("OAUTH-B", "human-b").statusCode()).isEqualTo(201);
        SecurityContextHolder.clearContext();
        assertThat(gateway.exists("BACKGROUND")).isTrue();
        assertThat(IDENTITY.tokenRequests()).isEqualTo(1);
        assertThat(BEARERS).hasSize(3).allSatisfy(header -> assertThat(header).startsWith("Bearer fixture-service-"));
        assertThat(USERS).containsOnly("absent");
        OAuth2AuthorizedClient client = clients.loadAuthorizedClient("inventory", "pricing-service");
        when(clock.instant()).thenReturn(client.getAccessToken().getExpiresAt().minusSeconds(31));
        assertThat(gateway.exists("BEFORE-RENEWAL")).isTrue();
        assertThat(IDENTITY.tokenRequests()).isEqualTo(1);
        when(clock.instant()).thenReturn(client.getAccessToken().getExpiresAt().minusSeconds(29));
        assertThat(gateway.exists("RENEWED")).isTrue();
        assertThat(IDENTITY.tokenRequests()).isEqualTo(2);
        String basic = "Basic "
                + Base64.getEncoder()
                        .encodeToString("pricing-service:isolated-test-only".getBytes(StandardCharsets.UTF_8));
        assertThat(IDENTITY.tokenAuthorization()).containsOnly(basic);
        assertThat(IDENTITY.tokenBodies()).allSatisfy(body -> {
            assertThat(body)
                    .contains("grant_type=client_credentials")
                    .doesNotContain("openid", "scope=", "client_secret");
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void doesNotRetryInventoryAuthenticationFailuresAndEvictsOnlyOn401(int status) throws Exception {
        RESPONSES.add(status);
        assertFailure(create("OAUTH-DENIED", "staff"), 502);
        assertThat(repository.existsById("OAUTH-DENIED")).isFalse();
        assertThat(IDENTITY.tokenRequests()).isEqualTo(1);
        assertThat(BEARERS).hasSize(1);
        OAuth2AuthorizedClient retained = clients.loadAuthorizedClient("inventory", "pricing-service");
        assertThat(retained == null).isEqualTo(status == 401);
        assertThat(breakers.circuitBreaker("inventory").getMetrics().getNumberOfBufferedCalls())
                .isZero();
        assertThat(create("OAUTH-RECOVERY", "staff").statusCode()).isEqualTo(201);
        assertThat(IDENTITY.tokenRequests()).isEqualTo(status == 401 ? 2 : 1);
    }

    @ParameterizedTest
    @CsvSource({"400,502", "401,502", "403,502", "429,503", "500,503", "503,503", "302,502"})
    void mapsTokenEndpointStatusWithoutResourceCallsRetriesOrStateMutation(int upstream, int expected)
            throws Exception {
        IDENTITY.reply(upstream, "{\"error\":\"invalid_client\",\"error_description\":\"" + MARKER + "\"}");
        assertFailure(create("OAUTH-TOKEN-FAIL", "staff"), expected);
        assertThat(IDENTITY.tokenRequests()).isEqualTo(1);
        assertThat(BEARERS).isEmpty();
        assertThat(repository.count()).isZero();
        assertThat(breakers.circuitBreaker("inventory").getMetrics().getNumberOfBufferedCalls())
                .isZero();
        assertThat((Object) clients.loadAuthorizedClient("inventory", "pricing-service"))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "not-json",
                "{}",
                "{\"token_type\":\"Bearer\",\"expires_in\":300}",
                "{\"access_token\":\" \",\"token_type\":\"Bearer\",\"expires_in\":300}",
                "{\"access_token\":\"value\",\"token_type\":\"Bearer\"}",
                "{\"access_token\":\"value\",\"token_type\":\"MAC\",\"expires_in\":300}",
                "{\"access_token\":\"value\",\"token_type\":\"DPoP\",\"expires_in\":300}",
                "{\"access_token\":\"value\",\"token_type\":\"Bearer\",\"expires_in\":0}",
                "{\"access_token\":\"value\",\"token_type\":\"Bearer\",\"expires_in\":-1}"
            })
    void rejectsMalformedOrIncompleteTokenResponsesWithoutCachingOrFallback(String body) throws Exception {
        IDENTITY.reply(200, body);
        assertFailure(create("OAUTH-MALFORMED", "staff"), 502);
        assertThat(IDENTITY.tokenRequests()).isEqualTo(1);
        assertThat(BEARERS).isEmpty();
        assertThat(repository.count()).isZero();
        assertThat((Object) clients.loadAuthorizedClient("inventory", "pricing-service"))
                .isNull();
    }

    @Test
    void tokenTimeoutIsBoundedNotRetriedAndDoesNotAffectAuthorizedLocalOperations() throws Exception {
        IDENTITY.tokenDelay(2500);
        long started = System.nanoTime();
        assertFailure(create("OAUTH-TIMEOUT", "staff"), 503);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        assertThat(IDENTITY.tokenRequests()).isEqualTo(1);
        assertThat(BEARERS).isEmpty();
        for (String route : List.of("/api/v1/pricing", "/api/v1/pricing/MISSING", "/api/v1/pricing/MISSING/cached")) {
            int status = request("GET", route, null, "staff").statusCode();
            assertThat(status).isEqualTo(route.equals("/api/v1/pricing") ? 200 : 404);
        }
        assertThat(IDENTITY.tokenRequests()).isEqualTo(1);
    }

    @Test
    void failedCredentialAcquisitionPreservesWarmCacheAndDoesNotExportProviderControlledDetails() throws Exception {
        PricingCacheEntry warm = new PricingCacheEntry(
                "OAUTH-CACHE",
                new java.math.BigDecimal("50"),
                java.math.BigDecimal.ONE,
                7,
                new java.math.BigDecimal("0.1"),
                new java.math.BigDecimal("100"));
        caches.getCache(PricingCacheService.CACHE_NAME).put("OAUTH-CACHE", warm);
        IDENTITY.reply(401, "{\"error\":\"invalid_client\",\"error_description\":\"" + MARKER + "\"}");
        try (EcsLogCapture logs = new EcsLogCapture("com.rentflow")) {
            assertFailure(create("OAUTH-CACHE", "private-human-marker"), 502);
            assertThat(caches.getCache(PricingCacheService.CACHE_NAME).get("OAUTH-CACHE", PricingCacheEntry.class))
                    .isEqualTo(warm);
            assertThat(repository.count()).isZero();
            assertThat(logs.events()).allSatisfy(event -> {
                assertThat(EcsLogCapture.encode(event, environment).toString())
                        .doesNotContain(MARKER, "private-human-marker", "isolated-test-only", "OAUTH-CACHE");
            });
        }
        tracing.forceFlush().join(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(SPANS.getFinishedSpanItems()).allSatisfy(span -> {
            assertThat(span.toString()).doesNotContain(MARKER, "private-human-marker", "isolated-test-only");
            // Standard HTTP target URLs retain their serial path. Security error events must not.
            assertThat(span.getEvents().toString()).doesNotContain("OAUTH-CACHE");
        });
        metrics.getMeters().stream()
                .filter(meter -> meter.getId().getName().equals("pricing.security.outbound.failures"))
                .forEach(meter -> assertThat(meter.getId().getTags())
                        .extracting(io.micrometer.core.instrument.Tag::getKey)
                        .containsExactlyInAnyOrder("reason", "dependency", "environment", "service"));
    }

    @Test
    void resourceRedirectIsNotFollowedAndDuplicateOrOpenCircuitSkipsTokenAcquisition() throws Exception {
        RESPONSES.add(302);
        assertFailure(create("OAUTH-REDIRECT", "staff"), 502);
        assertThat(BEARERS).hasSize(1);
        assertThat(create("OAUTH-DUPLICATE", "staff").statusCode()).isEqualTo(201);
        clients.removeAuthorizedClient("inventory", "pricing-service");
        int before = IDENTITY.tokenRequests();
        assertThat(create("OAUTH-DUPLICATE", "staff").statusCode()).isEqualTo(409);
        assertThat(IDENTITY.tokenRequests()).isEqualTo(before);
        breakers.circuitBreaker("inventory").transitionToOpenState();
        assertFailure(create("OAUTH-CIRCUIT", "staff"), 503);
        assertThat(IDENTITY.tokenRequests()).isEqualTo(before);
    }

    private void assertFailure(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.body())
                .contains(status == 502 ? "INVENTORY_SERVICE_ERROR" : "INVENTORY_SERVICE_UNAVAILABLE");
        assertThat(response.body()).doesNotContain(MARKER, "invalid_client", "isolated-test-only");
        assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    }

    @Test
    void usesCachedKeysAndMachineTokenDuringProviderOutageThenFailsClosedOnRenewal() throws Exception {
        assertThat(create("OAUTH-WARM", "staff").statusCode()).isEqualTo(201);
        IDENTITY.reply(503, "unavailable");
        IDENTITY.available(false);
        try {
            assertThat(create("OAUTH-CACHED", "other-staff").statusCode()).isEqualTo(201);
            assertThat(IDENTITY.tokenRequests()).isEqualTo(1);
            OAuth2AuthorizedClient client = clients.loadAuthorizedClient("inventory", "pricing-service");
            when(clock.instant())
                    .thenReturn(client.getAccessToken().getExpiresAt().plusSeconds(1));
            assertThatThrownBy(() -> gateway.exists("EXPIRED"))
                    .isInstanceOf(com.rentflow.service.InventoryServiceUnavailableException.class);
            assertThat(IDENTITY.tokenRequests()).isEqualTo(2);
            assertThat(BEARERS).hasSize(2);
        } finally {
            IDENTITY.available(true);
        }
    }

    private HttpResponse<String> create(String serial, String subject) throws Exception {
        return request("POST", "/api/v1/pricing", """
                {"serialNumber":"%s","price":100,"weekendRate":1,
                 "longRentalCondition":7,"longRentalDiscount":0.1,"deposit":200}
                """.formatted(serial), subject);
    }

    private HttpResponse<String> request(String method, String path, String body, String subject) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(
                    HttpRequest.newBuilder(URI.create(
                                    "http://127.0.0.1:" + environment.getProperty("local.server.port") + path))
                            .timeout(java.time.Duration.ofSeconds(8))
                            .header(
                                    "Authorization",
                                    "Bearer " + IDENTITY.token(subject, "pricing-swagger", SignedJwtFixture.STAFF))
                            .header("X-User-Id", "private-human-marker")
                            .header("Content-Type", "application/json")
                            .method(
                                    method,
                                    body == null
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    private static HttpServer inventory() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                BEARERS.add(exchange.getRequestHeaders().getFirst("Authorization"));
                String user = exchange.getRequestHeaders().getFirst("X-User-Id");
                USERS.add(user == null ? "absent" : user);
                Integer status = RESPONSES.poll();
                byte[] body = MARKER.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders()
                        .set(
                                "Location",
                                "http://127.0.0.1:" + server.getAddress().getPort() + "/redirected");
                if (status != null && status == 403) {
                    exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer error=\"insufficient_scope\"");
                }
                exchange.sendResponseHeaders(status == null ? 200 : status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Traces {
        @Bean
        SpanExporter securityTestSpans() {
            return SPANS;
        }
    }
}
