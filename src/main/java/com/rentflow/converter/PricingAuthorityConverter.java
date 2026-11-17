package com.rentflow.converter;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

public class PricingAuthorityConverter implements Converter<Jwt, Collection<GrantedAuthority>> {
    private static final Set<String> PERMISSIONS = Set.of("pricing:read", "pricing:list", "pricing:manage");

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        Set<GrantedAuthority> authorities = new LinkedHashSet<>(new JwtGrantedAuthoritiesConverter().convert(jwt));
        if (jwt.getClaim("resource_access") instanceof Map<?, ?> resources
                && resources.get("pricing-api") instanceof Map<?, ?> pricing
                && pricing.get("roles") instanceof Collection<?> roles) {
            for (Object role : roles) {
                if (role instanceof String permission && PERMISSIONS.contains(permission)) {
                    authorities.add(new SimpleGrantedAuthority("PERM_" + permission));
                }
            }
        }
        return authorities;
    }
}
