package com.rentflow.support;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@ContextConfiguration(initializers = RedisAclFixture.Initializer.class)
@TestPropertySource(properties = {"spring.data.redis.host=127.0.0.1", "spring.data.redis.port=1"})
@ActiveProfiles("test")
@Import(StaffHttpDefaults.class)
public abstract class PostgresIntegrationTest {

    protected static final String PRICING_USERNAME = "pricing";
    protected static final String PRICING_PASSWORD = "pricing-test";

    @Container
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.4-alpine")
            .withDatabaseName("rentflow")
            .withUsername("rentflow_admin")
            .withPassword("rentflow-admin-test")
            .withInitScript("testcontainers/init-pricing.sql");

    @BeforeEach
    void authenticateServiceCalls() {
        SignedJwtFixture.authenticateStaff();
    }

    @AfterEach
    void clearServiceAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @DynamicPropertySource
    static void registerDatasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("management.server.port", () -> 0);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", SignedJwtFixture.SHARED::issuer);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", SignedJwtFixture.SHARED::jwks);
        registry.add("spring.security.oauth2.client.provider.keycloak.token-uri", SignedJwtFixture.SHARED::tokenUri);
        registry.add("spring.security.oauth2.client.registration.inventory.client-secret", () -> "isolated-test-only");
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> PRICING_USERNAME);
        registry.add("spring.datasource.password", () -> PRICING_PASSWORD);
    }
}
