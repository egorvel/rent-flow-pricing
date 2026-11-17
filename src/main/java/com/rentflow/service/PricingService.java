package com.rentflow.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rentflow.model.Pricing;
import com.rentflow.model.PricingCacheEntry;
import com.rentflow.repository.PricingRepository;

import io.micrometer.observation.ObservationRegistry;

@Service
public class PricingService {

    private final PricingRepository repository;
    private final InventoryGateway inventoryGateway;
    private final PricingCacheService cacheService;
    private final ObservationRegistry observationRegistry;

    public PricingService(
            PricingRepository repository,
            InventoryGateway inventoryGateway,
            PricingCacheService cacheService,
            ObservationRegistry observationRegistry) {
        this.repository = repository;
        this.inventoryGateway = inventoryGateway;
        this.cacheService = cacheService;
        this.observationRegistry = observationRegistry;
    }

    @CacheEvict(cacheNames = PricingCacheService.CACHE_NAME, key = "#pricing.serialNumber")
    @PreAuthorize("@pricingAuthorizationPolicy.canManage()")
    public Pricing create(Pricing pricing) {
        if (repository.existsById(pricing.getSerialNumber())) {
            throw new PricingAlreadyExistsException(pricing.getSerialNumber());
        }
        if (!inventoryGateway.exists(pricing.getSerialNumber())) {
            throw new InventoryItemNotFoundException(pricing.getSerialNumber());
        }
        try {
            return repository.saveAndFlush(pricing);
        } catch (DataIntegrityViolationException exception) {
            throw new PricingAlreadyExistsException(pricing.getSerialNumber());
        }
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@pricingAuthorizationPolicy.canRead()")
    public Pricing get(String serialNumber) {
        return repository.findById(serialNumber).orElseThrow(() -> new PricingNotFoundException(serialNumber));
    }

    @PreAuthorize("@pricingAuthorizationPolicy.canRead()")
    public PricingCacheEntry getCached(String serialNumber) {
        return PricingCacheLookupContext.observe(observationRegistry, "single", () -> cacheService.get(serialNumber));
    }

    @PreAuthorize("@pricingAuthorizationPolicy.canRead()")
    public List<PricingCacheEntry> getCachedBatch(List<String> serialNumbers) {
        return PricingCacheLookupContext.observe(
                observationRegistry, "batch", () -> cacheService.getBatch(serialNumbers));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@pricingAuthorizationPolicy.canList()")
    public Page<Pricing> list(int page, int size, PricingSortField sortField, Sort.Direction direction) {
        List<Sort.Order> orders = new ArrayList<>();
        orders.add(new Sort.Order(direction, sortField.property()));
        if (sortField != PricingSortField.SERIAL_NUMBER) {
            orders.add(Sort.Order.asc("serialNumber"));
        }
        return repository.findAll(PageRequest.of(page, size, Sort.by(orders)));
    }

    @CacheEvict(cacheNames = PricingCacheService.CACHE_NAME, key = "#replacement.serialNumber")
    @Transactional
    @PreAuthorize("@pricingAuthorizationPolicy.canManage()")
    public Pricing replace(Pricing replacement) {
        Pricing pricing = repository
                .findById(replacement.getSerialNumber())
                .orElseThrow(() -> new PricingNotFoundException(replacement.getSerialNumber()));
        pricing.replaceDetails(replacement);
        return pricing;
    }

    @CacheEvict(cacheNames = PricingCacheService.CACHE_NAME, key = "#serialNumber")
    @Transactional
    @PreAuthorize("@pricingAuthorizationPolicy.canManage()")
    public void delete(String serialNumber) {
        Pricing pricing =
                repository.findById(serialNumber).orElseThrow(() -> new PricingNotFoundException(serialNumber));
        repository.delete(pricing);
    }
}
