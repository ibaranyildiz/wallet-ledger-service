package com.walletledger.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletledger.ApiTestBase;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

// Every account belongs to one user. Only the owner may see it, deposit into it,
// or send money from it. Anyone may send money TO it.
//
// The logged-in test user of ApiTestBase is "Ayse". Mehmet is a second user with his own token.
class OwnershipApiTest extends ApiTestBase {

    private Long mehmetUserId;
    private String mehmetAuthorization;
    private Long mehmetAccount;

    @BeforeEach
    void createMehmetWithAnAccount() throws Exception {
        String mehmetUsername = "mehmet_" + UUID.randomUUID().toString().substring(0, 8);
        mehmetUserId = register(mehmetUsername);
        mehmetAuthorization = logIn(mehmetUsername);

        String json = mockMvc.perform(post("/accounts")
                        .header(HttpHeaders.AUTHORIZATION, mehmetAuthorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"Mehmet\"}"))
                .andReturn().getResponse().getContentAsString();
        Integer id = JsonPath.read(json, "$.id");
        mehmetAccount = id.longValue();
        mockMvc.perform(post("/accounts/" + mehmetAccount + "/deposits")
                        .header(HttpHeaders.AUTHORIZATION, mehmetAuthorization)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 100.00}"))
                .andExpect(status().isCreated());
    }

    @Test
    void ownerCanSeeTheirAccount() throws Exception {
        mockMvc.perform(get("/accounts/" + mehmetAccount).header(HttpHeaders.AUTHORIZATION, mehmetAuthorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(100.00));
    }

    @Test
    void someoneElsesAccount_returns403() throws Exception {
        mockMvc.perform(get("/accounts/" + mehmetAccount).header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Account " + mehmetAccount + " belongs to another user"));
    }

    @Test
    void someoneElsesHistory_returns403() throws Exception {
        mockMvc.perform(get("/accounts/" + mehmetAccount + "/history").header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isForbidden());
    }

    @Test
    void depositIntoSomeoneElsesAccount_returns403() throws Exception {
        deposit(mehmetAccount, "50.00").andExpect(status().isForbidden());

        assertThat(mehmetBalance()).isEqualByComparingTo("100.00");
    }

    // The most important rule: nobody can spend someone else's money.
    @Test
    void transferFromSomeoneElsesAccount_returns403_andMovesNoMoney() throws Exception {
        Long ayse = createAccount("Ayse");

        transfer(mehmetAccount, ayse, "100.00").andExpect(status().isForbidden());

        assertThat(mehmetBalance()).isEqualByComparingTo("100.00");
        assertThat(balanceOf(ayse)).isEqualByComparingTo("0.00");
    }

    @Test
    void transferToSomeoneElsesAccount_isAllowed() throws Exception {
        Long ayse = createAccount("Ayse");
        deposit(ayse, "30.00");

        transfer(ayse, mehmetAccount, "30.00").andExpect(status().isCreated());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("0.00");
        assertThat(mehmetBalance()).isEqualByComparingTo("130.00");
    }

    // The EXTERNAL account belongs to nobody, so nobody can look at it.
    @Test
    void externalAccount_returns403() throws Exception {
        mockMvc.perform(get("/accounts/" + externalAccountId()).header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isForbidden());
    }

    @Test
    void newAccountBelongsToTheLoggedInUser() {
        Long ownerOfMehmetsAccount = jdbcTemplate.queryForObject(
                "SELECT user_id FROM accounts WHERE id = ?", Long.class, mehmetAccount);

        assertThat(ownerOfMehmetsAccount).isEqualTo(mehmetUserId);
    }

    // Like balanceOf() in ApiTestBase, but asked with Mehmet's token.
    private BigDecimal mehmetBalance() throws Exception {
        String json = mockMvc.perform(get("/accounts/" + mehmetAccount)
                        .header(HttpHeaders.AUTHORIZATION, mehmetAuthorization))
                .andReturn().getResponse().getContentAsString();
        Object balance = JsonPath.read(json, "$.balance");
        return new BigDecimal(balance.toString());
    }
}
