package com.ecommerce.gateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityConfigTest {

    private final SecurityConfig securityConfig = new SecurityConfig();

    private List<String> authorities(Jwt jwt) {
        AbstractAuthenticationToken token = securityConfig.jwtAuthenticationConverter().convert(jwt).block();
        return Objects.requireNonNull(token).getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
    }

    private Jwt jwt(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "none").subject("user");
        claims.forEach(builder::claim);
        return builder.build();
    }

    @Test
    void convert_shouldMapClientRolesToAuthoritiesWhenPresent() {
        //given
        Jwt jwt = jwt(Map.of("resource_access", Map.of("oauth2-pkce", Map.of("roles", List.of("ADMIN", "CUSTOMER")))));

        //when
        List<String> authorities = authorities(jwt);

        //then
        assertThat(authorities).containsExactly("ROLE_ADMIN", "ROLE_CUSTOMER");
    }

    @Test
    void convert_shouldReturnNoAuthorityWhenResourceAccessIsMissing() {
        //given
        Jwt jwt = jwt(Map.of());

        //when
        List<String> authorities = authorities(jwt);

        //then
        assertThat(authorities).isEmpty();
    }

    @Test
    void convert_shouldIgnoreRolesOfOtherClients() {
        //given
        Jwt jwt = jwt(Map.of("resource_access", Map.of("account", Map.of("roles", List.of("manage-account")))));

        //when
        List<String> authorities = authorities(jwt);

        //then
        assertThat(authorities).isEmpty();
    }

    @Test
    void convert_shouldReturnNoAuthorityWhenClientHasNoRoles() {
        //given
        Jwt jwt = jwt(Map.of("resource_access", Map.of("oauth2-pkce", Map.of())));

        //when
        List<String> authorities = authorities(jwt);

        //then
        assertThat(authorities).isEmpty();
    }
}
