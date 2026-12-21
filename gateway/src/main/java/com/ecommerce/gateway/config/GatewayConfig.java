package com.ecommerce.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;

@Configuration
public class GatewayConfig {

    private static final String GATEWAY_BREAKER = "gatewayBreaker";

    @Bean
    public RedisRateLimiter redisRateLimiter() {
        //defaultReplenishRate definit le nombre de requêtes autorisées par seconde
        //defaultBurstCapacity definit le nombre de requêtes autorisées en un seul coup
        //defaultRequestedToken
        return new RedisRateLimiter(1, 1, 1);
    }

    @Bean
    public KeyResolver keyResolver() {
        // IP du client sans résolution DNS inverse (getHostName bloquerait le thread Netty) ; sans adresse : clé vide → 403
        // shortcut: derrière un proxy tous les clients partagent la même IP, lire X-Forwarded-For si un proxy est ajouté
        return exchange -> Mono.justOrEmpty(exchange.getRequest().getRemoteAddress()).map(InetSocketAddress::getHostString);
    }

    @Bean
    public RouteLocator customRouteLocator(RouteLocatorBuilder builder,
                                           // localhost en local, http://eureka:8761 en Docker (gateway-docker.yml)
                                           @Value("${eureka.dashboard.url:http://localhost:8761}") String eurekaUrl) {
        return builder.routes()
                // Chemins publics courts /xxx/** réécrits en /api/v1/xxx/** : le prédicat porte sur le chemin court,
                // sinon /api/v1/xxx/12 est réécrit en double (regex non ancrée) en /api/v1/api/v1/xxx/12.
                // Le "/" reste dans le segment capturé, sinon /xxx n'est pas réécrit (404 côté service)
                // et /xxx/12 devient /api/v1/xxx12.
                .route("product-service", r -> r.path("/products/**")
                        // ordre des filtres = ordre de déclaration, chacun enveloppe les suivants :
                        // - rate limiter en premier : un seul jeton par requête client (placé après le retry, chaque
                        //   tentative consommerait un jeton et la 2e recevrait 429 au lieu du fallback) ;
                        // - circuit breaker avant le retry, sinon il attrape chaque échec et renvoie le fallback avant tout retry
                        .filters(f -> f
                                .requestRateLimiter(config -> config
                                        .setKeyResolver(keyResolver())
                                        .setRateLimiter(redisRateLimiter()))
                                .circuitBreaker(c -> c.setName(GATEWAY_BREAKER).setFallbackUri("forward:/products/fallback"))
                                .retry(retryConfig -> retryConfig
                                        .setRetries(3)
                                        .setMethods(HttpMethod.GET, HttpMethod.POST))
                                .rewritePath("/products(?<segment>/?.*)", "/api/v1/products${segment}"))
                        .uri("lb://PRODUCT-SERVICE"))
                .route("user-service", r -> r.path("/users/**")
                        .filters(f -> f
                                .circuitBreaker(c -> c.setName(GATEWAY_BREAKER).setFallbackUri("forward:/users/fallback"))
                                .rewritePath("/users(?<segment>/?.*)", "/api/v1/users${segment}"))
                        .uri("lb://USER-SERVICE"))
                .route("order-service", r -> r.path("/orders/**", "/cart/**")
                        .filters(f -> f
                                .circuitBreaker(c -> c.setName(GATEWAY_BREAKER).setFallbackUri("forward:/orders/fallback"))
                                .rewritePath("/(?<resource>orders|cart)(?<segment>/?.*)", "/api/v1/${resource}${segment}"))
                        .uri("lb://ORDER-SERVICE"))
                .route("eureka-service", r -> r.path("/eureka/main")
                        .filters(p -> p
                                .circuitBreaker(c -> c.setName(GATEWAY_BREAKER).setFallbackUri("forward:/eureka/fallback"))
                                .setPath("/"))
                        .uri(eurekaUrl))
                .route("eureka-server-static", r -> r.path("/eureka/**")
                        .uri(eurekaUrl))
                .build();
    }
}
