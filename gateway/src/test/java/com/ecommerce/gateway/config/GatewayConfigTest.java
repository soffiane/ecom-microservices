package com.ecommerce.gateway.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RateLimiter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// Routes Java de GatewayConfig (les routes YAML du gateway.yml sont commentées) : le test échoue si un prédicat
// ne correspond pas au chemin public court ou si une réécriture est fausse. Config-server et Eureka désactivés.
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "spring.cloud.config.enabled=false",
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:8088/realms/ecom-app"
})
class GatewayConfigTest {

    @Autowired
    private RouteLocator routeLocator;

    @Autowired
    private KeyResolver keyResolver;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    // pas de Redis pendant les tests : le rate limiter de la route product est simulé (autorise par défaut).
    // Remplacé par nom : selon le classpath du lanceur, un second bean "redisRateLimiter" peut être visible
    @MockitoBean(name = "redisRateLimiter")
    private RedisRateLimiter rateLimiter;

    @BeforeEach
    void setUp() {
        when(rateLimiter.isAllowed(anyString(), anyString())).thenReturn(Mono.just(new RateLimiter.Response(true, Map.of())));
        // breakers partagés par les tests du contexte
        //circuitBreakerRegistry.circuitBreaker("gatewayBreaker").reset();
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    private MockServerWebExchange exchange(String pathAndQuery) {
        // le KeyResolver lit l'adresse du client, toujours présente sur une vraie requête
        return MockServerWebExchange.from(MockServerHttpRequest.get(pathAndQuery)
                .remoteAddress(InetSocketAddress.createUnresolved("client-host", 50000)));
    }

    /**
     * Simule le passage dans la gateway : première route dont le prédicat accepte la requête, puis la chaîne de ses
     * filtres, terminée par l'appel au service. Renvoie {routeId, chemin transmis au service}, chemin null si un filtre
     * a arrêté la requête.
     */
    private String[] forward(MockServerWebExchange exchange, Function<ServerWebExchange, Mono<Void>> service) {
        Route route = routeLocator.getRoutes()
                .filterWhen(r -> Mono.from(r.getPredicate().apply(exchange)))
                .blockFirst();
        if (route == null) {
            return null;
        }
        AtomicReference<String> forwarded = new AtomicReference<>();
        runChain(route.getFilters(), 0, exchange, ex -> {
            String query = ex.getRequest().getURI().getRawQuery();
            forwarded.set(ex.getRequest().getURI().getRawPath() + (query == null ? "" : "?" + query));
            return service.apply(ex);
        }).block();
        return new String[]{route.getId(), forwarded.get()};
    }

    private String[] forward(MockServerWebExchange exchange) {
        return forward(exchange, ex -> Mono.empty());
    }

    private String[] forward(String pathAndQuery) {
        return forward(exchange(pathAndQuery));
    }

    private Mono<Void> runChain(List<GatewayFilter> filters, int index, ServerWebExchange exchange,
                                Function<ServerWebExchange, Mono<Void>> service) {
        if (index == filters.size()) {
            return service.apply(exchange);
        }
        return filters.get(index).filter(exchange, next -> runChain(filters, index + 1, next, service));
    }

    @ParameterizedTest
    @CsvSource({
            "/products,                product-service, /api/v1/products",
            "/products/,               product-service, /api/v1/products/",
            "/products/12,             product-service, /api/v1/products/12",
            "/products/search?name=tv, product-service, /api/v1/products/search?name=tv",
            "/users,                   user-service,    /api/v1/users",
            "/users/6b0ae07bf894a41c5e3f7533, user-service, /api/v1/users/6b0ae07bf894a41c5e3f7533",
            "/orders,                  order-service,   /api/v1/orders",
            "/cart,                    order-service,   /api/v1/cart",
            "/cart/items,              order-service,   /api/v1/cart/items",
            "/cart/items/15,           order-service,   /api/v1/cart/items/15"
    })
    void route_shouldRewritePublicPathToServiceApiPath(String path, String expectedRoute, String expectedForwardedPath) {
        //when
        String[] result = forward(path);

        //then
        assertEquals(expectedRoute, result[0]);
        assertEquals(expectedForwardedPath, result[1]);
    }

    @ParameterizedTest
    @CsvSource({
            "/docs/product/v3/api-docs, product-api-docs",
            "/docs/user/v3/api-docs,    user-api-docs",
            "/docs/order/v3/api-docs,   order-api-docs"
    })
    void apiDocsRoute_shouldForwardToServiceOpenApiSpec(String path, String expectedRoute) {
        //when
        String[] result = forward(path);

        //then
        assertEquals(expectedRoute, result[0]);
        assertEquals("/v3/api-docs", result[1]);
    }

    // les chemins /api/v1/... ne sont pas exposés : routés, ils seraient réécrits en /api/v1/api/v1/...
    @ParameterizedTest
    @CsvSource({"/api/v1/products/12", "/api/v1/users/6b0ae07bf894a41c5e3f7533", "/api/v1/cart/items", "/api/v1/orders"})
    void route_shouldNotMatchServiceApiPath(String path) {
        //when
        String[] result = forward(path);

        //then
        assertNull(result);
    }

    @Test
    void route_shouldNotMatchWhenPathOnlyStartsWithServicePrefix() {
        //when
        String[] result = forward("/productsX");

        //then
        assertNull(result);
    }

    @Test
    void productRoute_shouldRejectWithTooManyRequestsWhenRateLimitIsExceeded() {
        //given
        when(rateLimiter.isAllowed(anyString(), anyString())).thenReturn(Mono.just(new RateLimiter.Response(false, Map.of())));
        MockServerWebExchange exchange = exchange("/products/12");

        //when
        String[] result = forward(exchange);

        //then - quota checked per client host, request stopped before reaching product-service
        assertEquals("product-service", result[0]);
        assertNull(result[1]);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, exchange.getResponse().getStatusCode());
        verify(rateLimiter).isAllowed("product-service", "client-host");
    }

    @Test
    void userRoute_shouldNotBeRateLimited() {
        //when
        String[] result = forward("/users/6b0ae07bf894a41c5e3f7533");

        //then
        assertEquals("/api/v1/users/6b0ae07bf894a41c5e3f7533", result[1]);
        verify(rateLimiter, never()).isAllowed(anyString(), anyString());
    }

    @Test
    void productRoute_shouldUseOneTokenPerClientRequestAndFallBackWhenServiceIsDown() {
        //given - one token, then the quota is empty; product-service refuses every connection
        when(rateLimiter.isAllowed(anyString(), anyString())).thenReturn(
                Mono.just(new RateLimiter.Response(true, Map.of())),
                Mono.just(new RateLimiter.Response(false, Map.of())));
        AtomicInteger attempts = new AtomicInteger();
        MockServerWebExchange exchange = exchange("/products/12");

        //when
        // defer : comme le vrai routage, l'appel n'a lieu qu'à la souscription (le retry resouscrit)
        forward(exchange, ex -> Mono.defer(() -> {
            attempts.incrementAndGet();
            return Mono.error(new ConnectException("Connection refused"));
        }));

        //then - rate limiter outside the retry: checked once, 1 + 3 attempts, then the circuit breaker fallback (not 429)
        verify(rateLimiter, times(1)).isAllowed("product-service", "client-host");
        assertEquals(4, attempts.get());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
        // breaker propre à product : l'échec n'est pas compté pour les autres services
        assertEquals(1, circuitBreakerRegistry.circuitBreaker(GatewayConfig.PRODUCT_BREAKER).getMetrics().getNumberOfFailedCalls());
        assertEquals(0, circuitBreakerRegistry.circuitBreaker(GatewayConfig.USER_BREAKER).getMetrics().getNumberOfFailedCalls());
    }

    @Test
    void productRoute_shouldNotRetryPostWhenServiceIsDown() {
        //given - a POST may have been processed even if its response was lost: retrying it could create a duplicate
        AtomicInteger attempts = new AtomicInteger();
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/products")
                .remoteAddress(InetSocketAddress.createUnresolved("client-host", 50000)));

        //when
        forward(exchange, ex -> Mono.defer(() -> {
            attempts.incrementAndGet();
            return Mono.error(new ConnectException("Connection refused"));
        }));

        //then - a single attempt, then the fallback
        assertEquals(1, attempts.get());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exchange.getResponse().getStatusCode());
    }

    @Test
    void keyResolver_shouldUseAuthenticatedUserBeforeClientIp() {
        //given - two users behind the same IP get their own quota
        MockServerWebExchange exchange = MockServerWebExchange.builder(MockServerHttpRequest.get("/products")
                        .remoteAddress(InetSocketAddress.createUnresolved("client-host", 50000)))
                .principal(() -> "keycloak-user-id")
                .build();

        //when
        String key = keyResolver.resolve(exchange).block();

        //then
        assertEquals("user:keycloak-user-id", key);
    }

    @Test
    void eurekaRoutes_shouldTargetConfiguredEurekaUrlWithLocalhostByDefault() {
        //when
        List<String> uris = routeLocator.getRoutes()
                .filter(r -> r.getId().startsWith("eureka-"))
                .map(r -> r.getUri().toString())
                .collectList().block();

        //then - eureka.dashboard.url not set in this test: local default (http://eureka:8761 in gateway-docker.yml)
        assertEquals(List.of("http://localhost:8761", "http://localhost:8761"), uris);
    }

    @Test
    void keyResolver_shouldUseClientIpWithoutReverseDnsLookup() throws Exception {
        //given
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/products")
                .remoteAddress(new InetSocketAddress(InetAddress.getByAddress(new byte[]{10, 0, 0, 1}), 50000)));

        //when
        String key = keyResolver.resolve(exchange).block();

        //then
        assertEquals("10.0.0.1", key);
    }

    @Test
    void keyResolver_shouldReturnNoKeyWhenRemoteAddressIsMissing() {
        //given
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/products"));

        //when / then - empty key: the RequestRateLimiter rejects the request (403) instead of a NullPointerException
        assertTrue(keyResolver.resolve(exchange).blockOptional().isEmpty());
    }
}
