package com.ecommerce.order.controller;

import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import io.github.resilience4j.ratelimiter.annotation.RateLimiter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RefreshScope
public class MessageController {

    @Value("${message}")
    private String message;

    @GetMapping("/message")
    @RateLimiter(name = "rateLimiter", fallbackMethod = "getMessageFallback")
    public ResponseEntity<String> getMessage() {
        return ResponseEntity.ok(message);
    }

    // typé : seul un refus du rate limiter passe ici (429) ; une autre erreur n'est pas déguisée en succès
    public ResponseEntity<String> getMessageFallback(RequestNotPermitted e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body("Service indisponible : " + e.getMessage());
    }
}
