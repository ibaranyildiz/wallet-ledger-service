package com.walletledger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

// Shared setup for the API tests: the whole application with a real PostgreSQL container,
// plus the few request helpers that several test classes need.
// Test classes extend this class instead of repeating the annotations and helpers.
//
// Before every test a new user registers and logs in. The helpers below send their requests
// with this user's token, so the accounts they create belong to this user.
//
// OutboxPublisher does not run by itself in these tests: a test that wants its events sent to Kafka
// calls publishPendingEvents() itself, so it decides exactly when that happens.
// (OutboxSchedulingTest checks that the publisher does run by itself in the normal application.)
@SpringBootTest(properties = "wallet.outbox.scheduling-enabled=false")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
public abstract class ApiTestBase {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    // The logged-in test user: its id, and the value for the Authorization header ("Bearer <token>").
    protected Long userId;
    protected String authorization;

    @BeforeEach
    void registerAndLogInTestUser() throws Exception {
        String username = "user_" + UUID.randomUUID().toString().substring(0, 8);
        userId = register(username);
        authorization = logIn(username);
    }

    // Registers a user with the password "password123" and returns the new user's id.
    protected Long register(String username) throws Exception {
        String json = mockMvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\": \"" + username + "\", \"password\": \"password123\"}"))
                .andReturn().getResponse().getContentAsString();
        Integer id = JsonPath.read(json, "$.id");
        return id.longValue();
    }

    // Logs in a user registered by register() and returns "Bearer <token>".
    protected String logIn(String username) throws Exception {
        String json = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\": \"" + username + "\", \"password\": \"password123\"}"))
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(json, "$.accessToken");
    }

    protected Long createAccount(String ownerName) throws Exception {
        String json = mockMvc.perform(post("/accounts")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"" + ownerName + "\"}"))
                .andReturn().getResponse().getContentAsString();
        Integer id = JsonPath.read(json, "$.id");
        return id.longValue();
    }

    // deposit() and transfer() send a new random Idempotency-Key every time:
    // each call is a new money movement. IdempotencyApiTest sends its own keys.
    protected ResultActions deposit(Long accountId, String amount) throws Exception {
        return mockMvc.perform(post("/accounts/" + accountId + "/deposits")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": " + amount + "}"));
    }

    protected ResultActions transfer(Long fromAccountId, Long toAccountId, String amount) throws Exception {
        return mockMvc.perform(post("/transfers")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\": " + fromAccountId
                        + ", \"toAccountId\": " + toAccountId
                        + ", \"amount\": " + amount + "}"));
    }

    // Reads the balance through the API, as a client would.
    protected BigDecimal balanceOf(Long accountId) throws Exception {
        String json = mockMvc.perform(get("/accounts/" + accountId)
                        .header(HttpHeaders.AUTHORIZATION, authorization))
                .andReturn().getResponse().getContentAsString();
        Object balance = JsonPath.read(json, "$.balance");
        return new BigDecimal(balance.toString());
    }

    protected Long externalAccountId() {
        return jdbcTemplate.queryForObject("SELECT id FROM accounts WHERE type = 'EXTERNAL'", Long.class);
    }
}
