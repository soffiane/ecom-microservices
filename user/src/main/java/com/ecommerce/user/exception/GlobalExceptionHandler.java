package com.ecommerce.user.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(UserNotFoundException.class)
    public ResponseEntity<String> handleUserNotFoundException() {
        return ResponseEntity.notFound().build();
    }

    /**
     * Unreadable body (invalid JSON, unknown enum value such as an unknown role): 400 with a message
     * instead of Spring's empty 400. The Jackson details are not returned (internal class names).
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<String> handleHttpMessageNotReadableException() {
        return ResponseEntity.badRequest().body("Malformed request body");
    }

    /**
     * Spring Data translates MongoDB duplicate-key errors (code 11000) into DuplicateKeyException,
     * so the raw MongoWriteException never reaches the controller layer.
     * The only unique index on users is the email.
     */
    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<String> handleDuplicateKeyException() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body("Email already exists");
    }

    /**
     * Error status returned by Keycloak (KeycloakAdminService is the only RestClient caller in this module).
     * 409 = username or email already taken in Keycloak. Any other status (401/403: our admin account or client
     * is misconfigured, 404: unknown role/client) is our side's problem, not the caller's: 502, details only in the logs.
     */
    @ExceptionHandler(RestClientResponseException.class)
    public ResponseEntity<String> handleKeycloakResponseException(RestClientResponseException ex) {
        if (ex.getStatusCode().isSameCodeAs(HttpStatus.CONFLICT)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("Username or email already exists");
        }
        log.error("Keycloak call failed with {}: {}", ex.getStatusCode(), ex.getResponseBodyAsString());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("Identity provider error");
    }

    /**
     * Keycloak unreachable (connection refused, timeout).
     */
    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<String> handleKeycloakUnreachable(ResourceAccessException ex) {
        log.error("Keycloak is unreachable: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Identity provider unavailable");
    }
}
