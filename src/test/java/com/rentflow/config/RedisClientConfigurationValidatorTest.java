package com.rentflow.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RedisClientConfigurationValidatorTest {
    @TempDir
    Path directory;

    @Test
    void acceptsFileBackedCredentialsWithoutAConnection() throws IOException {
        MockEnvironment environment = files("pricing-cache", "private-test-password");
        assertThatCode(() -> new RedisClientConfigurationValidator(
                        properties("pricing-cache", "private-test-password"), environment))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsMissingBlankOrWrongIdentityAndUrlsWithoutCredentialOutput() throws IOException {
        MockEnvironment environment = files("pricing-cache", "private-test-password");
        for (String username : new String[] {null, "", " ", "default", "redis-admin"}) {
            rejected(properties(username, "private-test-password"), environment);
        }
        for (String password : new String[] {null, "", " "}) {
            rejected(properties("pricing-cache", password), environment);
        }
        DataRedisProperties properties = properties("pricing-cache", "private-test-password");
        properties.setUrl("redis://credential-marker@localhost:6379");
        rejected(properties, environment);
        rejected(properties("pricing-cache", "private-test-password"), new MockEnvironment());
    }

    @Test
    void rejectsInlineCredentialsEvenWithValidFilesAtLowerPrecedence() throws IOException {
        MockEnvironment environment = files("pricing-cache", "private-test-password");
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource("inline", Map.of("spring.data.redis.password", "override-marker")));
        rejected(properties("pricing-cache", "override-marker"), environment);
        environment.getPropertySources().remove("inline");
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource("inline", Map.of("spring.data.redis.username", "pricing-cache")));
        rejected(properties("pricing-cache", "private-test-password"), environment);
    }

    private MockEnvironment files(String username, String password) throws IOException {
        Files.writeString(directory.resolve("spring.data.redis.username"), username);
        Files.writeString(directory.resolve("spring.data.redis.password"), password);
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new ConfigTreePropertySource("test-files", directory));
        return environment;
    }

    private DataRedisProperties properties(String username, String password) {
        DataRedisProperties properties = new DataRedisProperties();
        properties.setUsername(username);
        properties.setPassword(password);
        return properties;
    }

    private void rejected(DataRedisProperties properties, MockEnvironment environment) {
        assertThatThrownBy(() -> new RedisClientConfigurationValidator(properties, environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Redis requires pricing-cache credentials from config-tree files and no URL")
                .hasNoCause();
    }
}
