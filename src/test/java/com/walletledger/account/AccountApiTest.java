package com.walletledger.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletledger.ApiTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

// Sends real HTTP-style requests to the controllers, with a real PostgreSQL behind them.
class AccountApiTest extends ApiTestBase {

    @Autowired
    private AccountRepository accountRepository;

    @Test
    void createAccount_returnsNewUserAccount() throws Exception {
        mockMvc.perform(post("/accounts")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"Ayse\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.ownerName").value("Ayse"))
                .andExpect(jsonPath("$.type").value("USER"))
                .andExpect(jsonPath("$.balance").value(0.0))
                .andExpect(jsonPath("$.createdAt").isNotEmpty());
    }

    @Test
    void getAccount_returnsTheAccountThatWasCreated() throws Exception {
        String createdJson = mockMvc.perform(post("/accounts")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"Mehmet\"}"))
                .andReturn().getResponse().getContentAsString();
        Integer accountId = JsonPath.read(createdJson, "$.id");
        String createdAt = JsonPath.read(createdJson, "$.createdAt");

        // createdAt must be the same as in the create response. (On Linux they once differed:
        // Java had nanoseconds, the database keeps microseconds.)
        mockMvc.perform(get("/accounts/" + accountId).header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(accountId))
                .andExpect(jsonPath("$.ownerName").value("Mehmet"))
                .andExpect(jsonPath("$.createdAt").value(createdAt));
    }

    @Test
    void getAccount_unknownId_returns404() throws Exception {
        mockMvc.perform(get("/accounts/999999").header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Account not found: 999999"));
    }

    @Test
    void createAccount_blankOwnerName_returns400() throws Exception {
        mockMvc.perform(post("/accounts")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"  \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void externalAccount_existsExactlyOnce_becauseOfTheMigration() {
        long externalAccounts = accountRepository.findAll().stream()
                .filter(account -> account.getType() == AccountType.EXTERNAL)
                .count();

        assertThat(externalAccounts).isEqualTo(1);
    }
}
