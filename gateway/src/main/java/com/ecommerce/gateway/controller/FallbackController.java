package com.ecommerce.gateway.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

// @RequestMapping (toutes méthodes) : forward:/xxx/fallback garde la méthode d'origine, un @GetMapping répondrait 405 à un POST
@RestController
public class FallbackController {

    @GetMapping("/products/fallback")
    public ResponseEntity<String> productServiceFallback() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Product service is down. Please try again later.");
    }

    @PostMapping("/products/fallback")
    public ResponseEntity<String> productServicePostFallback() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Product service is down. Please try again later.");
    }

    @PostMapping("/orders/fallback")
    public ResponseEntity<String> orderServiceFallback() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Order service is down. Please try again later.");
    }

    @DeleteMapping("/orders/fallback")
    public ResponseEntity<String> orderServiceDeleteFallback() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Order service is down. Please try again later.");
    }

    @GetMapping("/users/fallback")
    public ResponseEntity<String> userServiceFallback() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("User service is down. Please try again later.");
    }

    @PutMapping("/users/fallback")
    public ResponseEntity<String> userServicePutFallback() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("User service is down. Please try again later.");
    }

    @GetMapping("/eureka/fallback")
    public ResponseEntity<String> eurekaServiceFallback() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Eureka service is down. Please try again later.");
    }
}
