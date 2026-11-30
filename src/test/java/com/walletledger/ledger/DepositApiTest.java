package com.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletledger.TestcontainersConfiguration;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

// Tests for deposits and for the ledger rules, against a real PostgreSQL.
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DepositApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void deposit_increasesTheBalance() throws Exception {
        Long accountId = createAccount("Ayse");

        deposit(accountId, "100.50")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("DEPOSIT"))
                .andExpect(jsonPath("$.toAccountId").value(accountId))
                .andExpect(jsonPath("$.amount").value(100.50));

        assertThat(balanceOf(accountId)).isEqualByComparingTo("100.50");
    }

    // The JSON must show money the same way the database stores it: always 2 decimals.
    @Test
    void deposit_amountIsReturnedWithTwoDecimals() throws Exception {
        Long accountId = createAccount("Selin");

        deposit(accountId, "100.5")
                .andExpect(status().isCreated())
                .andExpect(content().string(containsString("\"amount\":100.50")));
    }

    @Test
    void twoDeposits_balanceIsTheirSum() throws Exception {
        Long accountId = createAccount("Mehmet");

        deposit(accountId, "100.00").andExpect(status().isCreated());
        deposit(accountId, "25.75").andExpect(status().isCreated());

        assertThat(balanceOf(accountId)).isEqualByComparingTo("125.75");
    }

    // Invariant 1: the ledger entries of a transfer add up to zero.
    @Test
    void deposit_writesTwoEntriesThatSumToZero() throws Exception {
        Long accountId = createAccount("Zeynep");

        String json = deposit(accountId, "40.00").andReturn().getResponse().getContentAsString();
        Integer transferId = JsonPath.read(json, "$.id");

        Integer entryCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE transfer_id = ?", Integer.class, transferId);
        BigDecimal entrySum = jdbcTemplate.queryForObject(
                "SELECT SUM(amount) FROM ledger_entries WHERE transfer_id = ?", BigDecimal.class, transferId);

        assertThat(entryCount).isEqualTo(2);
        assertThat(entrySum).isEqualByComparingTo("0");
    }

    // Because every transfer sums to zero, the whole ledger must also sum to zero:
    // all the money in user accounts came out of the EXTERNAL account.
    @Test
    void wholeLedger_alwaysSumsToZero() throws Exception {
        Long accountId = createAccount("Can");
        deposit(accountId, "300.00").andExpect(status().isCreated());

        BigDecimal ledgerSum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM ledger_entries", BigDecimal.class);

        assertThat(ledgerSum).isEqualByComparingTo("0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-10.00", "10.555"})
    void deposit_invalidAmount_returns400(String amount) throws Exception {
        Long accountId = createAccount("Elif");

        deposit(accountId, amount)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        assertThat(balanceOf(accountId)).isEqualByComparingTo("0");
    }

    @Test
    void deposit_missingAmount_returns400() throws Exception {
        Long accountId = createAccount("Burak");

        mockMvc.perform(post("/accounts/" + accountId + "/deposits")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deposit_unknownAccount_returns404() throws Exception {
        deposit(999999L, "10.00").andExpect(status().isNotFound());
    }

    @Test
    void deposit_intoExternalAccount_returns400() throws Exception {
        Long externalId = jdbcTemplate.queryForObject(
                "SELECT id FROM accounts WHERE type = 'EXTERNAL'", Long.class);

        deposit(externalId, "10.00")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Deposits are only allowed into USER accounts"));
    }

    // Invariant 5: the ledger is append-only. The database trigger refuses changes.
    @Test
    void ledgerEntries_cannotBeUpdatedOrDeleted() throws Exception {
        Long accountId = createAccount("Deniz");
        deposit(accountId, "50.00").andExpect(status().isCreated());

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE ledger_entries SET amount = 1000000 WHERE account_id = ?", accountId))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM ledger_entries WHERE account_id = ?", accountId))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        assertThat(balanceOf(accountId)).isEqualByComparingTo("50.00");
    }

    // ---- small helpers used by the tests above ----

    private Long createAccount(String ownerName) throws Exception {
        String json = mockMvc.perform(post("/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ownerName\": \"" + ownerName + "\"}"))
                .andReturn().getResponse().getContentAsString();
        Integer id = JsonPath.read(json, "$.id");
        return id.longValue();
    }

    private ResultActions deposit(Long accountId, String amount) throws Exception {
        return mockMvc.perform(post("/accounts/" + accountId + "/deposits")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": " + amount + "}"));
    }

    // Reads the balance through the API, as a client would.
    private BigDecimal balanceOf(Long accountId) throws Exception {
        String json = mockMvc.perform(get("/accounts/" + accountId))
                .andReturn().getResponse().getContentAsString();
        Object balance = JsonPath.read(json, "$.balance");
        return new BigDecimal(balance.toString());
    }
}
