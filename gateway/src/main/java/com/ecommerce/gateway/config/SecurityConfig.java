package com.ecommerce.gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    private static final String CLIENT_ID = "oauth2-pkce";

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http
                // CSRF désactivé sans risque : API sans session ni cookie d'authentification (JWT Bearer ou endpoints publics),
                // le navigateur n'envoie donc aucun identifiant automatiquement ; sessions désactivées pour le garantir
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(exchange -> exchange
                        // dashboard Eureka (routes /eureka/main et /eureka/**) : public, comme avant la sécurité
                        .pathMatchers("/eureka/**").permitAll()
                        // probes pour le healthcheck Docker / Kubernetes : statut seul (UP/DOWN), sans détails ;
                        // /actuator/health complet (détails des dépendances) reste derrière un token
                        .pathMatchers("/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        // documentation d'API : Swagger UI de la gateway et specs des services (déjà publiques sur chaque service)
                        .pathMatchers("/swagger-ui.html", "/swagger-ui/**", "/webjars/**", "/v3/api-docs/**", "/docs/**").permitAll()
                        .pathMatchers("/products/**").hasRole("PRODUCT")
                        // inscription libre : création de compte sans token (le compte reçoit ensuite le rôle USER)
                        .pathMatchers(HttpMethod.POST, "/users").permitAll()
                        .pathMatchers("/users/**").hasRole("USER")
                        .pathMatchers("/orders/**").hasRole("ORDER")
                        .pathMatchers("/cart/**").hasRole("ORDER")
                        // sans règle explicite, un chemin serait refusé à tous ; ici il exige au moins un JWT valide
                        .anyExchange().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())))
                .build();
    }

    // Rôles du client Keycloak (resource_access.<client>.roles) → ROLE_<rôle> ; aucun rôle si le claim manque
    Converter<Jwt, Mono<AbstractAuthenticationToken>> jwtAuthenticationConverter() {
        ReactiveJwtAuthenticationConverter converter = new ReactiveJwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> Flux.fromIterable(clientRoles(jwt))
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role)));
        return converter;
    }

    private static List<?> clientRoles(Jwt jwt) {
        Map<String, Object> resourceAccess = jwt.getClaimAsMap("resource_access");
        if (resourceAccess != null
                && resourceAccess.get(CLIENT_ID) instanceof Map<?, ?> client
                && client.get("roles") instanceof List<?> roles) {
            return roles;
        }
        return List.of();
    }
}
