package com.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletledger.ApiTestBase;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

// Tests for transfers between two user accounts, one request at a time.
// What happens with many requests at the same time is tested in TransferConcurrencyTest.
class TransferApiTest extends ApiTestBase {

    @Test
    void transfer_movesMoneyFromSenderToReceiver() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        transfer(ayse, mehmet, "30.00")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("TRANSFER"))
                .andExpect(jsonPath("$.fromAccountId").value(ayse))
                .andExpect(jsonPath("$.toAccountId").value(mehmet))
                .andExpect(jsonPath("$.amount").value(30.00));

        assertThat(balanceOf(ayse)).isEqualByComparingTo("70.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("30.00");
    }

    // Invariant 1: the ledger entries of a transfer add up to zero.
    @Test
    void transfer_writesTwoEntriesThatSumToZero() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        String json = transfer(ayse, mehmet, "45.50").andReturn().getResponse().getContentAsString();
        Integer transferId = JsonPath.read(json, "$.id");

        Integer entryCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE transfer_id = ?", Integer.class, transferId);
        BigDecimal entrySum = jdbcTemplate.queryForObject(
                "SELECT SUM(amount) FROM ledger_entries WHERE transfer_id = ?", BigDecimal.class, transferId);

        assertThat(entryCount).isEqualTo(2);
        assertThat(entrySum).isEqualByComparingTo("0");
    }

    @Test
    void transfer_ofTheWholeBalance_isAllowed() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        transfer(ayse, mehmet, "100.00").andExpect(status().isCreated());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("0.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("100.00");
    }

    // Invariant 3: a user account never goes below zero.
    @Test
    void transfer_moreThanTheBalance_returns422_andNothingMoves() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        transfer(ayse, mehmet, "100.01")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value("Insufficient funds in account " + ayse));

        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("0.00");
    }

    @Test
    void transfer_fromAnEmptyAccount_returns422() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");

        transfer(ayse, mehmet, "0.01").andExpect(status().isUnprocessableContent());
    }

    @Test
    void transfer_toTheSameAccount_returns400() throws Exception {
        Long ayse = createAccount("Ayse");
        deposit(ayse, "100.00");

        transfer(ayse, ayse, "10.00")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Cannot transfer to the same account"));
    }

    @Test
    void transfer_unknownSender_returns404() throws Exception {
        Long mehmet = createAccount("Mehmet");

        transfer(999999L, mehmet, "10.00").andExpect(status().isNotFound());
    }

    @Test
    void transfer_unknownReceiver_returns404_andNothingMoves() throws Exception {
        Long ayse = createAccount("Ayse");
        deposit(ayse, "100.00");

        transfer(ayse, 999999L, "10.00").andExpect(status().isNotFound());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
    }

    // The EXTERNAL account may go below zero, so it must not be usable in a transfer.
    // Otherwise anyone could create money with POST /transfers.
    @Test
    void transfer_fromTheExternalAccount_returns400() throws Exception {
        Long ayse = createAccount("Ayse");

        transfer(externalAccountId(), ayse, "1000.00")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Transfers are only allowed between USER accounts"));

        assertThat(balanceOf(ayse)).isEqualByComparingTo("0.00");
    }

    @Test
    void transfer_toTheExternalAccount_returns400() throws Exception {
        Long ayse = createAccount("Ayse");
        deposit(ayse, "100.00");

        transfer(ayse, externalAccountId(), "10.00").andExpect(status().isBadRequest());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-10.00", "10.555", "null"})
    void transfer_invalidAmount_returns400(String amount) throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        transfer(ayse, mehmet, amount).andExpect(status().isBadRequest());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
    }

    @Test
    void wholeLedger_stillSumsToZero_afterTransfers() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "200.00");
        transfer(ayse, mehmet, "75.25").andExpect(status().isCreated());
        transfer(mehmet, ayse, "5.25").andExpect(status().isCreated());

        BigDecimal ledgerSum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM ledger_entries", BigDecimal.class);

        assertThat(ledgerSum).isEqualByComparingTo("0");
        assertThat(balanceOf(ayse)).isEqualByComparingTo("130.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("70.00");
    }
}
