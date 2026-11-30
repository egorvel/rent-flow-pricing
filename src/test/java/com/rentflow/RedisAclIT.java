package com.rentflow;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.rentflow.config.PricingCacheErrorHandler;
import com.rentflow.model.Pricing;
import com.rentflow.repository.PricingRepository;
import com.rentflow.support.EcsLogCapture;
import com.rentflow.support.PostgresIntegrationTest;
import com.rentflow.support.RedisAclFixture;

import io.micrometer.core.instrument.MeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RedisAclIT extends PostgresIntegrationTest {
    private static final String KEY = "rentflow:pricing:v1:pricingBySerial::ACL-ITEM";

    private static final int REDIS_PORT = findUnusedPort();

    @Container
    static final GenericContainer<?> REDIS = RedisAclFixture.container()
            .withCreateContainerCmdModifier(command -> command.getHostConfig()
                    .withPortBindings(new PortBinding(
                            Ports.Binding.bindIpAndPort("127.0.0.1", REDIS_PORT), new ExposedPort(6379))));

    @Autowired
    MockMvc http;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    RedisConnectionFactory connectionFactory;

    @Autowired
    MeterRegistry meters;

    @Autowired
    CacheManager caches;

    @MockitoSpyBean
    PricingRepository repository;

    private StringRedisTemplate admin;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @BeforeEach
    void prepare() {
        admin = RedisAclFixture.admin(REDIS);
        RedisAclFixture.restore(admin);
        admin.delete(admin.keys("rentflow:pricing:*"));
        repository.deleteAllInBatch();
        repository.saveAndFlush(new Pricing(
                "ACL-ITEM",
                new BigDecimal("125.50"),
                new BigDecimal("1.25"),
                7,
                new BigDecimal("0.10"),
                new BigDecimal("300.00")));
    }

    @AfterEach
    void cleanUp() {
        RedisAclFixture.restore(admin);
        ((LettuceConnectionFactory) admin.getConnectionFactory()).destroy();
    }

    @Test
    void permitsCacheCommandsButDeniesOtherKeysAndAdministrativeCommands() {
        redis.opsForValue().set(KEY, "cached", Duration.ofSeconds(30));
        assertThat(redis.opsForValue().get(KEY)).isEqualTo("cached");
        assertThat(redis.opsForValue().multiGet(List.of(KEY))).containsExactly("cached");
        assertThat(admin.getExpire(KEY)).isPositive().isLessThanOrEqualTo(30);
        assertThatThrownBy(() -> redis.opsForValue().get("another-service:key"))
                .rootCause()
                .hasMessageContaining("NOPERM");
        assertThatThrownBy(() -> redis.opsForValue().multiGet(List.of(KEY, "another-service:key")))
                .rootCause()
                .hasMessageContaining("NOPERM");
        assertThatThrownBy(() -> redis.keys("rentflow:pricing:*")).rootCause().hasMessageContaining("NOPERM");
        assertThatThrownBy(() -> RedisAclFixture.command(redis, "FLUSHDB"))
                .rootCause()
                .hasMessageContaining("NOPERM");
        assertThatThrownBy(() -> RedisAclFixture.command(redis, "EVAL", "return 1", "0"))
                .rootCause()
                .hasMessageContaining("NOPERM");
        assertThat(redis.delete(KEY)).isTrue();
    }

    @Test
    void rejectsAnonymousDefaultAndIncorrectPasswords() {
        for (String user : new String[] {null, "default", "pricing-cache"}) {
            RedisStandaloneConfiguration configuration =
                    new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379));
            if (user != null) {
                configuration.setUsername(user);
                configuration.setPassword("wrong-test-password");
            }
            LettuceConnectionFactory factory = new LettuceConnectionFactory(configuration);
            factory.afterPropertiesSet();
            try {
                assertThatThrownBy(() ->
                                new StringRedisTemplate(factory).opsForValue().get(KEY))
                        .isInstanceOf(RuntimeException.class);
            } finally {
                factory.destroy();
            }
        }
    }

    @Test
    void reconnectsAfterRedisRestartsWithoutRestartingPricing() throws Exception {
        http.perform(get("/api/v1/pricing/ACL-ITEM/cached")).andExpect(status().isOk());
        double errorsBefore = errors("get");
        String containerId = REDIS.getContainerId();
        REDIS.getDockerClient().stopContainerCmd(containerId).withTimeout(1).exec();
        try {
            http.perform(get("/api/v1/pricing/ACL-ITEM/cached"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.price").value(125.50));
            http.perform(get("/readyz")).andExpect(status().isOk());
            assertThat(errors("get")).isGreaterThan(errorsBefore);
        } finally {
            REDIS.getDockerClient().startContainerCmd(containerId).exec();
        }
        Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(10)).waitUntilReady(REDIS);
        RedisCache cache = (RedisCache) caches.getCache("pricingBySerial");
        long hitsBefore = cache.getStatistics().getHits();
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (cache.getStatistics().getHits() == hitsBefore && System.nanoTime() < deadline) {
            http.perform(get("/api/v1/pricing/ACL-ITEM/cached")).andExpect(status().isOk());
            Thread.sleep(100);
        }
        assertThat(cache.getStatistics().getHits()).isGreaterThan(hitsBefore);
        clearInvocations(repository);
        http.perform(get("/api/v1/pricing/ACL-ITEM/cached")).andExpect(status().isOk());
        verify(repository, times(0)).findById("ACL-ITEM");
    }

    @ParameterizedTest
    @ValueSource(strings = {"authentication", "authorization"})
    void securityFaultsFallBackKeepWritesAndRecoverRealCacheHits(String fault) throws Exception {
        http.perform(get("/api/v1/pricing/ACL-ITEM/cached")).andExpect(status().isOk());
        assertThat(admin.opsForValue().get(KEY)).contains("125.50");
        double getErrors = errors("get");
        double evictErrors = errors("evict");
        if (fault.equals("authentication")) {
            RedisAclFixture.command(
                    admin, "ACL", "SETUSER", "pricing-cache", "resetpass", ">isolated-invalid-password");
            ((LettuceConnectionFactory) connectionFactory).resetConnection();
        } else {
            RedisAclFixture.command(admin, "ACL", "SETUSER", "pricing-cache", "-get", "-mget", "-set", "-del");
        }
        try (EcsLogCapture logs = new EcsLogCapture(PricingCacheErrorHandler.class.getName())) {
            http.perform(get("/api/v1/pricing/ACL-ITEM/cached"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.price").value(125.50));
            http.perform(post("/api/v1/pricing/batch/cached")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("[\"ACL-ITEM\"]"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].price").value(125.50));
            http.perform(
                            put("/api/v1/pricing/ACL-ITEM")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            "{\"serialNumber\":\"ACL-ITEM\",\"price\":250,\"weekendRate\":1,\"longRentalCondition\":7,\"longRentalDiscount\":0.1,\"deposit\":300}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.price").value(250));
            http.perform(get("/readyz")).andExpect(status().isOk());
            assertThat(errors("get")).isGreaterThan(getErrors);
            assertThat(errors("evict")).isGreaterThan(evictErrors);
            assertThat(logs.events()).isNotEmpty().allSatisfy(event -> {
                assertThat(event.getThrowableProxy()).isNull();
                assertThat(event.getFormattedMessage()).doesNotContain("isolated-invalid-password");
            });
        } finally {
            RedisAclFixture.restore(admin);
            ((LettuceConnectionFactory) connectionFactory).resetConnection();
        }
        // Failed eviction retains the old value; a successful authorized deletion restores freshness.
        assertThat(admin.opsForValue().get(KEY)).contains("125.50");
        assertThat(redis.delete(KEY)).isTrue();
        clearInvocations(repository);
        http.perform(get("/api/v1/pricing/ACL-ITEM/cached"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.price").value(250));
        http.perform(get("/api/v1/pricing/ACL-ITEM/cached")).andExpect(status().isOk());
        verify(repository, times(1)).findById("ACL-ITEM");
        clearInvocations(repository);
        http.perform(post("/api/v1/pricing/batch/cached")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[\"ACL-ITEM\"]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].price").value(250));
        verify(repository, times(0)).findAllById(List.of("ACL-ITEM"));
    }

    private static int findUnusedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not reserve the Redis restart test port");
        }
    }

    private double errors(String operation) {
        return meters.get("pricing.cache.errors")
                .tag("operation", operation)
                .counter()
                .count();
    }
}
