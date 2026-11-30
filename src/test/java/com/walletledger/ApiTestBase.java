package com.walletledger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

// Shared setup for the API tests: the whole application with a real PostgreSQL container,
// plus the few request helpers that several test classes need.
// Test classes extend this class instead of repeating the annotations and helpers.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
public abstract class ApiTestBase {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    protected Long createAccount(String ownerName) throws Exception {
        String json = mockMvc.perform(post("/accounts")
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
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": " + amount + "}"));
    }

    protected ResultActions transfer(Long fromAccountId, Long toAccountId, String amount) throws Exception {
        return mockMvc.perform(post("/transfers")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\": " + fromAccountId
                        + ", \"toAccountId\": " + toAccountId
                        + ", \"amount\": " + amount + "}"));
    }

    // Reads the balance through the API, as a client would.
    protected BigDecimal balanceOf(Long accountId) throws Exception {
        String json = mockMvc.perform(get("/accounts/" + accountId))
                .andReturn().getResponse().getContentAsString();
        Object balance = JsonPath.read(json, "$.balance");
        return new BigDecimal(balance.toString());
    }

    protected Long externalAccountId() {
        return jdbcTemplate.queryForObject("SELECT id FROM accounts WHERE type = 'EXTERNAL'", Long.class);
    }
}
