package com.ecommerce.gateway.controller;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.reactive.server.WebTestClient;

// forward:/xxx/fallback garde la méthode de la requête d'origine : un fallback limité à GET répondrait 405 à un POST
class FallbackControllerTest {

    private final WebTestClient client = WebTestClient.bindToController(new FallbackController()).build();

    @ParameterizedTest
    @CsvSource({
            "GET,    /products/fallback, Product service is down. Please try again later.",
            "POST,   /orders/fallback,   Order service is down. Please try again later.",
            "DELETE, /orders/fallback,   Order service is down. Please try again later.",
            "PUT,    /users/fallback,    User service is down. Please try again later.",
            "POST,   /products/fallback, Product service is down. Please try again later.",
            "GET,    /eureka/fallback,   Eureka service is down. Please try again later."
    })
    void fallback_shouldReturnServiceUnavailableWhateverTheMethod(String method, String path, String message) {
        //when / then
        client.method(HttpMethod.valueOf(method)).uri(path)
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody(String.class).isEqualTo(message);
    }
}
