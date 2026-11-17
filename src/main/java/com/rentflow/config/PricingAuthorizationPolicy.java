package com.rentflow.config;

import java.util.Set;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

public final class PricingAuthorizationPolicy {
    private static final Set<String> HUMAN_CLIENTS = Set.of("pricing-swagger", "rentflow-pkce-check");

    public boolean canRead() {
        return canRead(SecurityContextHolder.getContext().getAuthentication());
    }

    public boolean canList() {
        return canList(SecurityContextHolder.getContext().getAuthentication());
    }

    public boolean canManage() {
        return canManage(SecurityContextHolder.getContext().getAuthentication());
    }

    public boolean canRead(Authentication authentication) {
        return allowed(authentication, "pricing:read");
    }

    public boolean canList(Authentication authentication) {
        return allowed(authentication, "pricing:list");
    }

    public boolean canManage(Authentication authentication) {
        return allowed(authentication, "pricing:manage");
    }

    private boolean allowed(Authentication authentication, String permission) {
        return authentication instanceof JwtAuthenticationToken token
                && token.isAuthenticated()
                && HUMAN_CLIENTS.contains(token.getToken().getClaimAsString("azp"))
                && token.getAuthorities().stream()
                        .anyMatch(authority -> ("PERM_" + permission).equals(authority.getAuthority()));
    }
}
