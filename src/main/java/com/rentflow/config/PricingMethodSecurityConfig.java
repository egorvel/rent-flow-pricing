package com.rentflow.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.observation.SecurityObservationSettings;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class PricingMethodSecurityConfig {
    @Bean
    Clock securityClock() {
        return Clock.systemUTC();
    }

    @Bean
    PricingAuthorizationPolicy pricingAuthorizationPolicy() {
        return new PricingAuthorizationPolicy();
    }

    @Bean
    SecurityObservationSettings pricingSecurityObservationSettings() {
        // Use the bounded denial counter/diagnostic, without framework authorization detail spans.
        return SecurityObservationSettings.noObservations();
    }
}
