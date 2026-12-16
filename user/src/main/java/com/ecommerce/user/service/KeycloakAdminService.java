package com.ecommerce.user.service;

import com.ecommerce.user.dto.UserRequest;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class KeycloakAdminService {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    // marge avant l'expiration du token : un token sur le point d'expirer n'est pas réutilisé
    private static final long TOKEN_EXPIRY_MARGIN_SECONDS = 10;
    private static final String PASSWORD = "password";

    private final RestClient restClient;
    private final String adminUsername;
    private final String adminPassword;
    private final String realm;
    private final String clientId;
    private final String keycloakServerUrl;
    private final String clientUid;

    // un seul token (et une seule session Keycloak) réutilisé jusqu'à son expiration ; deux appels simultanés
    // peuvent en demander chacun un, sans conséquence
    private final AtomicReference<CachedToken> cachedToken = new AtomicReference<>();

    public KeycloakAdminService(@Value("${keycloak.admin.server.url}") String keycloakServerUrl,
                                @Value("${keycloak.admin.username}") String adminUsername,
                                @Value("${keycloak.admin.password}") String adminPassword,
                                @Value("${keycloak.admin.realm}") String realm,
                                @Value("${keycloak.admin.client.id}") String clientId,
                                @Value("${keycloak.app.client.uid}") String clientUid) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        requestFactory.setReadTimeout(READ_TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.adminUsername = adminUsername;
        this.adminPassword = adminPassword;
        this.realm = realm;
        this.clientId = clientId;
        this.keycloakServerUrl = keycloakServerUrl;
        this.clientUid = clientUid;
    }

    public String getAdminAccessToken() {
        CachedToken current = cachedToken.get();
        if (current != null && Instant.now().isBefore(current.expiresAt())) {
            return current.value();
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", PASSWORD);
        form.add("client_id", clientId);
        form.add("username", adminUsername);
        form.add(PASSWORD, adminPassword);

        // 4xx/5xx (mauvais identifiants, client inconnu…) → RestClientResponseException
        TokenResponse response = restClient.post()
                .uri(keycloakServerUrl + "/realms/{realm}/protocol/openid-connect/token", realm)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(TokenResponse.class);

        if (response == null || response.accessToken() == null) {
            throw new IllegalStateException("Keycloak token endpoint returned no access_token");
        }
        if (response.expiresIn() != null && response.expiresIn() > TOKEN_EXPIRY_MARGIN_SECONDS) {
            cachedToken.set(new CachedToken(response.accessToken(),
                    Instant.now().plusSeconds(response.expiresIn() - TOKEN_EXPIRY_MARGIN_SECONDS)));
        }
        return response.accessToken();
    }

    public String createNewUser(UserRequest userRequest) {
        Map<String, Object> user = Map.of(
                "username", userRequest.getUsername(),
                "email", userRequest.getEmail(),
                "enabled", true,
                "firstName", userRequest.getFirstName(),
                "lastName", userRequest.getLastName(),
                "credentials", List.of(Map.of("type", PASSWORD, "value", userRequest.getPassword(), "temporary", false)));

        // 4xx/5xx (409 username/email déjà pris, 403 droits manquants…) → RestClientResponseException
        ResponseEntity<Void> responseEntity = restClient.post()
                .uri(keycloakServerUrl + "/admin/realms/{realm}/users", realm)
                .headers(headers -> headers.setBearerAuth(getAdminAccessToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(user)
                .retrieve()
                .toBodilessEntity();

        // Keycloak renvoie l'id du nouvel utilisateur uniquement dans le header Location (.../users/{id})
        URI location = responseEntity.getHeaders().getLocation();
        if (location == null) {
            throw new IllegalStateException("Keycloak did not provide a location header");
        }

        String keycloakId = location.toString();
        return keycloakId.substring(keycloakId.lastIndexOf("/") + 1);
    }

    public void deleteUser(String userId) {
        restClient.delete()
                .uri(keycloakServerUrl + "/admin/realms/{realm}/users/{userId}", realm, userId)
                .headers(headers -> headers.setBearerAuth(getAdminAccessToken()))
                .retrieve()
                .toBodilessEntity();
    }

    private Map<String, Object> getClientRoleRepresentation(String roleName) {
        return restClient.get()
                .uri(keycloakServerUrl + "/admin/realms/{realm}/clients/{clientUuid}/roles/{roleName}", realm, clientUid, roleName)
                .headers(headers -> headers.setBearerAuth(getAdminAccessToken()))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    // 4xx/5xx (rôle ou utilisateur inconnu, droits manquants…) → RestClientResponseException
    public void assignClientRoleToUser(String roleName, String userId) {
        Map<String, Object> clientRoleRepresentation = getClientRoleRepresentation(roleName);

        restClient.post()
                .uri(keycloakServerUrl + "/admin/realms/{realm}/users/{userId}/role-mappings/clients/{clientUuid}", realm, userId, clientUid)
                .headers(headers -> headers.setBearerAuth(getAdminAccessToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(List.of(clientRoleRepresentation))
                .retrieve()
                .toBodilessEntity();
    }

    private record TokenResponse(@JsonProperty("access_token") String accessToken,
                                 @JsonProperty("expires_in") Long expiresIn) {
    }

    private record CachedToken(String value, Instant expiresAt) {
    }
}
