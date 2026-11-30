package com.rentflow.config;

import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class RedisClientConfigurationValidator {
    public RedisClientConfigurationValidator(DataRedisProperties properties, ConfigurableEnvironment environment) {
        if (!"pricing-cache".equals(properties.getUsername())
                || !StringUtils.hasText(properties.getPassword())
                || StringUtils.hasText(properties.getUrl())
                || !fromConfigTree(environment, "spring.data.redis.username")
                || !fromConfigTree(environment, "spring.data.redis.password")) {
            throw new IllegalStateException(
                    "Redis requires pricing-cache credentials from config-tree files and no URL");
        }
    }

    private static boolean fromConfigTree(ConfigurableEnvironment environment, String name) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (!ConfigurationPropertySources.isAttachedConfigurationPropertySource(source)
                    && source.containsProperty(name)) {
                return source instanceof ConfigTreePropertySource;
            }
        }
        return false;
    }
}
