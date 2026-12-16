package com.ecommerce.user.service;

import com.ecommerce.user.dto.UserRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class KeycloakAdminServiceTest {

    private static final String SERVER_URL = "http://keycloak.test";
    private static final String TOKEN_URL = SERVER_URL + "/realms/ecom-app/protocol/openid-connect/token";
    private static final String USERS_URL = SERVER_URL + "/admin/realms/ecom-app/users";
    private static final String CLIENT_UUID = "client-uuid";

    private MockRestServiceServer server;
    private KeycloakAdminService keycloakAdminService;

    @BeforeEach
    void setUp() {
        keycloakAdminService = new KeycloakAdminService(SERVER_URL, "admin", "admin-pwd", "ecom-app", "admin-cli", CLIENT_UUID);
        // le service crée son RestClient lui-même : on le remplace par un client branché sur le faux serveur
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(keycloakAdminService, "restClient", builder.build());
    }

    private ResponseActions expectToken() {
        return server.expect(requestTo(TOKEN_URL)).andExpect(method(HttpMethod.POST));
    }

    private void respondWithToken() {
        expectToken().andRespond(withSuccess("{\"access_token\":\"" + "admin-token" + "\",\"expires_in\":60}", MediaType.APPLICATION_JSON));
    }

    private UserRequest userRequest() {
        return UserRequest.builder()
                .username("usernew")
                .password("usernew-pwd")
                .email("usernew@email.com")
                .firstName("New First Name")
                .lastName("New Last Name")
                .phone("1234567890")
                .build();
    }

    @Test
    void getAdminAccessToken_shouldPostPasswordGrantAndReturnAccessToken() {
        //given
        expectToken()
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().formDataContains(Map.of(
                        "grant_type", "password",
                        "client_id", "admin-cli",
                        "username", "admin",
                        "password", "admin-pwd")))
                .andRespond(withSuccess("{\"access_token\":\"admin-token\"}", MediaType.APPLICATION_JSON));

        //when
        String token = keycloakAdminService.getAdminAccessToken();

        //then
        assertEquals("admin-token", token);
        server.verify();
    }

    @Test
    void getAdminAccessToken_shouldThrowWhenClientIsRejected() {
        //given
        expectToken().andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"invalid_client\"}"));

        //when / then
        assertThrows(HttpClientErrorException.Unauthorized.class, () -> keycloakAdminService.getAdminAccessToken());
    }

    @Test
    void getAdminAccessToken_shouldThrowWhenResponseHasNoAccessToken() {
        //given
        expectToken().andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        //when / then
        assertThrows(IllegalStateException.class, () -> keycloakAdminService.getAdminAccessToken());
    }

    @Test
    void createNewUser_shouldPostUserRepresentationAndReturnIdFromLocation() {
        //given
        respondWithToken();
        server.expect(requestTo(USERS_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer admin-token"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.username").value("usernew"))
                .andExpect(jsonPath("$.email").value("usernew@email.com"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.firstName").value("New First Name"))
                .andExpect(jsonPath("$.lastName").value("New Last Name"))
                .andExpect(jsonPath("$.credentials[0].type").value("password"))
                .andExpect(jsonPath("$.credentials[0].value").value("usernew-pwd"))
                .andExpect(jsonPath("$.credentials[0].temporary").value(false))
                .andRespond(withStatus(HttpStatus.CREATED).location(URI.create(USERS_URL + "/kc-user-id")));

        //when
        String keycloakId = keycloakAdminService.createNewUser(userRequest());

        //then
        assertEquals("kc-user-id", keycloakId);
        server.verify();
    }

    @Test
    void createNewUser_shouldThrowWhenLocationHeaderIsMissing() {
        //given
        respondWithToken();
        server.expect(requestTo(USERS_URL)).andRespond(withStatus(HttpStatus.CREATED));

        UserRequest request = userRequest();

        //when / then
        assertThrows(IllegalStateException.class, () -> keycloakAdminService.createNewUser(request));
    }

    @Test
    void createNewUser_shouldThrowWhenAdminLacksPermission() {
        //given
        respondWithToken();
        server.expect(requestTo(USERS_URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));

        UserRequest request = userRequest();

        //when / then
        assertThrows(HttpClientErrorException.Forbidden.class, () -> keycloakAdminService.createNewUser(request));
    }

    @Test
    void createNewUser_shouldThrowWhenUsernameAlreadyExists() {
        //given
        respondWithToken();
        server.expect(requestTo(USERS_URL)).andRespond(withStatus(HttpStatus.CONFLICT));

        UserRequest request = userRequest();

        //when / then
        assertThrows(HttpClientErrorException.Conflict.class, () -> keycloakAdminService.createNewUser(request));
    }

    @Test
    void assignClientRoleToUser_shouldPostClientRoleOnClientRoleMappings() {
        //given
        respondWithToken();
        server.expect(requestTo(SERVER_URL + "/admin/realms/ecom-app/clients/" + CLIENT_UUID + "/roles/USER"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer admin-token"))
                .andRespond(withSuccess("{\"id\":\"role-id\",\"name\":\"USER\",\"clientRole\":true}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(USERS_URL + "/kc-user-id/role-mappings/clients/" + CLIENT_UUID))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer admin-token"))
                .andExpect(jsonPath("$[0].id").value("role-id"))
                .andExpect(jsonPath("$[0].name").value("USER"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));

        //when
        keycloakAdminService.assignClientRoleToUser("USER", "kc-user-id");

        //then
        server.verify();
    }

    @Test
    void assignClientRoleToUser_shouldThrowWhenRoleDoesNotExist() {
        //given
        respondWithToken();
        server.expect(requestTo(SERVER_URL + "/admin/realms/ecom-app/clients/" + CLIENT_UUID + "/roles/UNKNOWN"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        //when / then
        assertThrows(HttpClientErrorException.NotFound.class,
                () -> keycloakAdminService.assignClientRoleToUser("UNKNOWN", "kc-user-id"));
    }

    @Test
    void getAdminAccessToken_shouldReuseTokenUntilItExpires() {
        //given
        respondWithToken();

        //when
        String first = keycloakAdminService.getAdminAccessToken();
        String second = keycloakAdminService.getAdminAccessToken();

        //then
        assertEquals("admin-token", first);
        assertEquals("admin-token", second);
        server.verify();
    }

    @Test
    void getAdminAccessToken_shouldRequestNewTokenWhenTokenIsAboutToExpire() {
        //given
        expectToken().andRespond(withSuccess("{\"access_token\":\"short-1\",\"expires_in\":5}", MediaType.APPLICATION_JSON));
        expectToken().andRespond(withSuccess("{\"access_token\":\"short-2\",\"expires_in\":5}", MediaType.APPLICATION_JSON));

        //when
        String first = keycloakAdminService.getAdminAccessToken();
        String second = keycloakAdminService.getAdminAccessToken();

        //then
        assertEquals("short-1", first);
        assertEquals("short-2", second);
        server.verify();
    }

    @Test
    void getAdminAccessToken_shouldNotCacheTokenWhenRequestFails() {
        //given
        expectToken().andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        respondWithToken();

        //when
        assertThrows(HttpClientErrorException.Unauthorized.class, () -> keycloakAdminService.getAdminAccessToken());
        String token = keycloakAdminService.getAdminAccessToken();

        //then
        assertEquals("admin-token", token);
        server.verify();
    }

    @Test
    void deleteUser_shouldDeleteUserWithAdminBearerToken() {
        //given
        respondWithToken();
        server.expect(requestTo(USERS_URL + "/kc-user-id"))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer admin-token"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));

        //when
        keycloakAdminService.deleteUser("kc-user-id");

        //then
        server.verify();
    }
}
