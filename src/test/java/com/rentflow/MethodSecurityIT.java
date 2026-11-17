package com.rentflow;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

import com.rentflow.config.PricingMethodSecurityConfig;
import com.rentflow.repository.PricingRepository;
import com.rentflow.service.InventoryGateway;
import com.rentflow.service.PricingCacheService;
import com.rentflow.service.PricingNotFoundException;
import com.rentflow.service.PricingService;
import com.rentflow.support.SignedJwtFixture;

import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MethodSecurityIT {
    @Test
    void securesActualBusinessProxyInANonWebContextWithoutHumanRequestState() {
        PricingRepository repository = mock(PricingRepository.class);
        when(repository.findById("MISSING")).thenReturn(Optional.empty());
        new ApplicationContextRunner()
                .withUserConfiguration(PricingMethodSecurityConfig.class)
                .withBean(
                        PricingService.class,
                        () -> new PricingService(
                                repository,
                                mock(InventoryGateway.class),
                                mock(PricingCacheService.class),
                                ObservationRegistry.NOOP))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    PricingService pricing = context.getBean(PricingService.class);
                    try {
                        SecurityContextHolder.clearContext();
                        assertThatThrownBy(() -> pricing.get("MISSING")).isInstanceOf(AccessDeniedException.class);
                        verifyNoInteractions(repository);
                        SignedJwtFixture.authenticateStaff();
                        assertThatThrownBy(() -> pricing.get("MISSING")).isInstanceOf(PricingNotFoundException.class);
                        verify(repository).findById("MISSING");
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                });
    }
}
