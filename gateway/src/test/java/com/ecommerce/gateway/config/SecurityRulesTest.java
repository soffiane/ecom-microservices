package com.ecommerce.gateway.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.filter.ratelimit.RateLimiter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

// Règles d'accès de SecurityConfig, à travers le vrai serveur : le décodeur JWT est simulé (pas de Keycloak),
// les services en aval n'existent pas (Eureka désactivé) → une requête autorisée finit en fallback 503, jamais en 401/403.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.cloud.config.enabled=false",
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:8088/realms/ecom-app",
        // comme gateway.yml (non chargé ici : config-server désactivé)
        "management.endpoint.health.probes.enabled=true"
})
class SecurityRulesTest {

    @Value("${local.server.port}")
    private int port;

    @MockitoBean
    private ReactiveJwtDecoder jwtDecoder;

    @MockitoBean(name = "redisRateLimiter")
    private RedisRateLimiter rateLimiter;

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).responseTimeout(Duration.ofSeconds(10)).build();
        when(rateLimiter.isAllowed(anyString(), anyString())).thenReturn(Mono.just(new RateLimiter.Response(true, Map.of())));
        when(jwtDecoder.decode("user-token")).thenReturn(Mono.just(jwtWithRoles("USER")));
        when(jwtDecoder.decode("product-token")).thenReturn(Mono.just(jwtWithRoles("PRODUCT")));
    }

    private Jwt jwtWithRoles(String... roles) {
        return Jwt.withTokenValue("token").header("alg", "none").subject("user")
                .claim("resource_access", Map.of("oauth2-pkce", Map.of("roles", List.of(roles))))
                .build();
    }

    private HttpStatus status(String path, String token) {
        WebTestClient.RequestHeadersSpec<?> request = client.get().uri(path);
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
        return HttpStatus.valueOf(request.exchange().returnResult(Void.class).getStatus().value());
    }

    @Test
    void protectedRoute_shouldReturnUnauthorizedWithoutToken() {
        assertThat(status("/products", null)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void protectedRoute_shouldReturnForbiddenWhenRoleIsMissing() {
        assertThat(status("/products", "user-token")).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void protectedRoute_shouldLetRequestThroughWhenRoleIsPresent() {
        assertThat(status("/products", "product-token")).isNotIn(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN);
    }

    @Test
    void eurekaDashboard_shouldBePublic() {
        assertThat(status("/eureka/main", null)).isNotIn(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN);
    }

    @Test
    void healthProbes_shouldBePublicButFullHealthShouldRequireToken() {
        assertThat(status("/actuator/health/liveness", null)).isEqualTo(HttpStatus.OK);
        assertThat(status("/actuator/health/readiness", null)).isEqualTo(HttpStatus.OK);
        assertThat(status("/actuator/health", null)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void apiDocumentation_shouldBePublic() {
        assertThat(status("/swagger-ui.html", null)).isNotIn(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN);
        assertThat(status("/v3/api-docs/swagger-config", null)).isEqualTo(HttpStatus.OK);
        assertThat(status("/docs/product/v3/api-docs", null)).isNotIn(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN);
    }

    @Test
    void unlistedPath_shouldRequireAuthentication() {
        assertThat(status("/unknown", null)).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(status("/unknown", "user-token")).isNotIn(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN);
    }

    @Test
    void signUp_shouldBePublic() {
        HttpStatus signUp = HttpStatus.valueOf(client.post().uri("/users").header("Content-Type", "application/json").bodyValue("{}")
                .exchange().returnResult(Void.class).getStatus().value());

        assertThat(signUp).isNotIn(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN);
        assertThat(status("/users", null)).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
