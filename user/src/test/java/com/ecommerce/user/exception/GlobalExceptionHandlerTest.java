package com.ecommerce.user.exception;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class GlobalExceptionHandlerTest {

    @Test
    void shouldReturnNotFoundWhenUserNotFoundExceptionThrown() {
        //given
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        //when
        ResponseEntity<String> response = handler.handleUserNotFoundException();

        //then
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertNull(response.getBody());
    }

    @Test
    void shouldReturnGenericMessageWhenBodyIsMalformed() {
        //given
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        //when
        ResponseEntity<String> response = handler.handleHttpMessageNotReadableException();

        //then
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("Malformed request body", response.getBody());
    }

    @Test
    void shouldReturnConflictWhenDuplicateKeyExceptionThrown() {
        //given
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        //when
        ResponseEntity<String> response = handler.handleDuplicateKeyException();

        //then
        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals("Email already exists", response.getBody());
    }

    @Test
    void shouldReturnConflictWhenKeycloakReportsExistingUser() {
        //given
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        HttpClientErrorException exception = HttpClientErrorException.create(HttpStatus.CONFLICT, "Conflict", null,
                "{\"errorMessage\":\"User exists with same username\"}".getBytes(), null);

        //when
        ResponseEntity<String> response = handler.handleKeycloakResponseException(exception);

        //then
        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals("Username or email already exists", response.getBody());
    }

    @Test
    void shouldReturnBadGatewayWhenKeycloakRejectsAdminAccount() {
        //given
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        HttpClientErrorException exception = HttpClientErrorException.create(HttpStatus.FORBIDDEN, "Forbidden", null,
                "{\"error\":\"HTTP 403 Forbidden\"}".getBytes(), null);

        //when
        ResponseEntity<String> response = handler.handleKeycloakResponseException(exception);

        //then
        assertEquals(HttpStatus.BAD_GATEWAY, response.getStatusCode());
        assertEquals("Identity provider error", response.getBody());
    }

    @Test
    void shouldReturnBadGatewayWhenKeycloakFails() {
        //given
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        HttpServerErrorException exception = HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal Server Error", null, null, null);

        //when
        ResponseEntity<String> response = handler.handleKeycloakResponseException(exception);

        //then
        assertEquals(HttpStatus.BAD_GATEWAY, response.getStatusCode());
        assertEquals("Identity provider error", response.getBody());
    }

    @Test
    void shouldReturnServiceUnavailableWhenKeycloakIsUnreachable() {
        //given
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ResourceAccessException exception = new ResourceAccessException("I/O error: Connection refused");

        //when
        ResponseEntity<String> response = handler.handleKeycloakUnreachable(exception);

        //then
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertEquals("Identity provider unavailable", response.getBody());
    }
}
