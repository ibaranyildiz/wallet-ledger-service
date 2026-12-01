package com.walletledger.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.walletledger.ApiTestBase;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.ResultActions;

// Registration, login, and what happens to requests without a valid token.
// (ApiTestBase has already registered and logged in one user before each test.)
class AuthApiTest extends ApiTestBase {

    @Autowired
    private JwtEncoder jwtEncoder;

    @Test
    void register_returnsTheNewUserWithoutPassword() throws Exception {
        registerRequest("ayse_1", "password123")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.username").value("ayse_1"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void register_storesOnlyABcryptHashOfThePassword() throws Exception {
        registerRequest("ayse_2", "password123").andExpect(status().isCreated());

        String storedHash = jdbcTemplate.queryForObject(
                "SELECT password_hash FROM users WHERE username = 'ayse_2'", String.class);
        assertThat(storedHash).startsWith("$2a$").doesNotContain("password123");
    }

    @Test
    void register_sameUsernameTwice_returns409() throws Exception {
        registerRequest("ayse_3", "password123").andExpect(status().isCreated());

        registerRequest("ayse_3", "other-password")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Username is already taken: ayse_3"));
    }

    @Test
    void register_invalidUsernameOrShortPassword_returns400() throws Exception {
        registerRequest("Ayse", "password123").andExpect(status().isBadRequest());
        registerRequest("ay", "password123").andExpect(status().isBadRequest());
        registerRequest("ayse_4", "short").andExpect(status().isBadRequest());
    }

    // 40 characters pass the @Size(max = 72) check, but "ş" takes 2 bytes, so this is 80 bytes:
    // more than BCrypt can use.
    @Test
    void register_passwordLongerThan72Bytes_returns400() throws Exception {
        registerRequest("ayse_5", "ş".repeat(40))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Password must be at most 72 bytes"));
    }

    @Test
    void login_returnsABearerToken() throws Exception {
        registerRequest("ayse_6", "password123");

        loginRequest("ayse_6", "password123")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresInSeconds").value(3600));
    }

    // Both answers are exactly the same, so they do not tell which part was wrong.
    @Test
    void login_wrongPasswordAndUnknownUser_return401WithTheSameMessage() throws Exception {
        registerRequest("ayse_7", "password123");

        loginRequest("ayse_7", "wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid username or password"));
        loginRequest("nobody_here", "password123")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid username or password"));
    }

    @Test
    void requestWithoutToken_returns401() throws Exception {
        Long accountId = createAccount("Ayse");

        mockMvc.perform(get("/accounts/" + accountId)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"Ayse\"}"))
                .andExpect(status().isUnauthorized());
    }

    // The middle part of a JWT is only Base64, not encrypted: anyone can read and change it.
    // Here we change the user id inside the token. The signature no longer matches, so it is refused.
    @Test
    void tokenWithAChangedUserId_returns401() throws Exception {
        Long accountId = createAccount("Ayse");
        String[] parts = authorization.substring("Bearer ".length()).split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String changedPayload = payload.replace("\"sub\":\"" + userId + "\"", "\"sub\":\"1\"");
        assertThat(changedPayload).isNotEqualTo(payload);
        String changedToken = parts[0] + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(changedPayload.getBytes(StandardCharsets.UTF_8))
                + "." + parts[2];

        mockMvc.perform(get("/accounts/" + accountId).header(HttpHeaders.AUTHORIZATION, "Bearer " + changedToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void expiredToken_returns401() throws Exception {
        Long accountId = createAccount("Ayse");
        // Signed with the real key, but it expired an hour ago.
        Instant twoHoursAgo = Instant.now().minus(Duration.ofHours(2));
        String expiredToken = signToken(jwtEncoder, twoHoursAgo, twoHoursAgo.plus(Duration.ofHours(1)));

        mockMvc.perform(get("/accounts/" + accountId).header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredToken))
                .andExpect(status().isUnauthorized());
    }

    // Someone who does not know our secret key makes their own token for our test user.
    @Test
    void tokenSignedWithAnotherKey_returns401() throws Exception {
        Long accountId = createAccount("Ayse");
        byte[] otherKey = "a-completely-different-secret-key-0123456789".getBytes(StandardCharsets.UTF_8);
        JwtEncoder otherEncoder = new NimbusJwtEncoder(new ImmutableSecret<>(new SecretKeySpec(otherKey, "HmacSHA256")));
        String forgedToken = signToken(otherEncoder, Instant.now(), Instant.now().plus(Duration.ofHours(1)));

        mockMvc.perform(get("/accounts/" + accountId).header(HttpHeaders.AUTHORIZATION, "Bearer " + forgedToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void swaggerWorksWithoutTokenAndHasTheAuthorizeButton() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.securitySchemes.bearerToken.scheme").value("bearer"));
    }

    private ResultActions registerRequest(String username, String password) throws Exception {
        return mockMvc.perform(post("/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\": \"" + username + "\", \"password\": \"" + password + "\"}"));
    }

    private ResultActions loginRequest(String username, String password) throws Exception {
        return mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\": \"" + username + "\", \"password\": \"" + password + "\"}"));
    }

    // A token for the test user, with the given times, signed by the given encoder.
    private String signToken(JwtEncoder encoder, Instant issuedAt, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(userId.toString())
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
