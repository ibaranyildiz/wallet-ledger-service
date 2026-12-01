package com.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletledger.ApiTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;

// Tests for GET /accounts/{id}/history: the account statement, one page at a time.
class HistoryApiTest extends ApiTestBase {

    @Test
    void history_showsEntriesNewestFirst_withSignedAmountsAndCounterparty() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");
        transfer(ayse, mehmet, "30.00");

        history(ayse, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                // Newest first: the transfer, then the deposit.
                .andExpect(jsonPath("$.content[0].type").value("TRANSFER"))
                .andExpect(jsonPath("$.content[0].amount").value(-30.00))
                .andExpect(jsonPath("$.content[0].counterpartyAccountId").value(mehmet))
                .andExpect(jsonPath("$.content[1].type").value("DEPOSIT"))
                .andExpect(jsonPath("$.content[1].amount").value(100.00))
                .andExpect(jsonPath("$.content[1].counterpartyAccountId").value(externalAccountId()));

        // The receiver sees the same transfer with a positive amount and Ayse as counterparty.
        history(mehmet, "")
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].amount").value(30.00))
                .andExpect(jsonPath("$.content[0].counterpartyAccountId").value(ayse));
    }

    // An account sees only its own entries, never the entries of other accounts.
    @Test
    void history_containsOnlyTheEntriesOfThatAccount() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        Long zeynep = createAccount("Zeynep");
        deposit(ayse, "100.00");
        deposit(zeynep, "50.00");
        transfer(ayse, mehmet, "10.00");

        history(zeynep, "")
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    @Test
    void history_ofANewAccount_isEmpty() throws Exception {
        Long ayse = createAccount("Ayse");

        history(ayse, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)))
                .andExpect(jsonPath("$.page.totalElements").value(0))
                .andExpect(jsonPath("$.page.totalPages").value(0));
    }

    @Test
    void history_isSplitIntoPages() throws Exception {
        Long ayse = createAccount("Ayse");
        for (int i = 1; i <= 5; i++) {
            deposit(ayse, i + ".00");
        }

        // 5 entries, 2 per page: pages of 2, 2 and 1. Deposits of 5, 4 | 3, 2 | 1 (newest first).
        history(ayse, "?page=0&size=2")
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].amount").value(5.00))
                .andExpect(jsonPath("$.content[1].amount").value(4.00))
                .andExpect(jsonPath("$.page.size").value(2))
                .andExpect(jsonPath("$.page.number").value(0))
                .andExpect(jsonPath("$.page.totalElements").value(5))
                .andExpect(jsonPath("$.page.totalPages").value(3));
        history(ayse, "?page=1&size=2")
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].amount").value(3.00))
                .andExpect(jsonPath("$.content[1].amount").value(2.00));
        history(ayse, "?page=2&size=2")
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].amount").value(1.00));
    }

    @Test
    void history_pageBeyondTheLastPage_isEmpty() throws Exception {
        Long ayse = createAccount("Ayse");
        deposit(ayse, "10.00");

        history(ayse, "?page=5&size=2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)))
                .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    @Test
    void history_defaultsToPage0WithSize20() throws Exception {
        Long ayse = createAccount("Ayse");
        for (int i = 0; i < 21; i++) {
            deposit(ayse, "1.00");
        }

        history(ayse, "")
                .andExpect(jsonPath("$.content", hasSize(20)))
                .andExpect(jsonPath("$.page.size").value(20))
                .andExpect(jsonPath("$.page.number").value(0))
                .andExpect(jsonPath("$.page.totalPages").value(2));
    }

    @Test
    void history_unknownAccount_returns404() throws Exception {
        history(999999L, "").andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @CsvSource({"page=-1", "size=0", "size=101", "page=abc", "size=abc"})
    void history_invalidPagingParameters_return400(String query) throws Exception {
        Long ayse = createAccount("Ayse");

        history(ayse, "?" + query).andExpect(status().isBadRequest());
    }

    @Test
    void history_sizeOf100_isAllowed() throws Exception {
        Long ayse = createAccount("Ayse");

        history(ayse, "?size=100").andExpect(status().isOk());
    }

    // The history must agree with the balance: the amounts of all entries add up to the balance.
    @Test
    void history_amountsAddUpToTheBalance() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "200.00");
        transfer(ayse, mehmet, "75.25");
        transfer(mehmet, ayse, "5.25");

        history(ayse, "")
                .andExpect(jsonPath("$.content", hasSize(3)))
                .andExpect(jsonPath("$.content[?(@.amount == -75.25)]", hasSize(1)))
                .andExpect(jsonPath("$.content[?(@.amount == 5.25)]", hasSize(1)))
                .andExpect(jsonPath("$.content[?(@.amount == 200.00)]", hasSize(1)));
        assertThat(balanceOf(ayse)).isEqualByComparingTo("130.00");
    }

    private ResultActions history(Long accountId, String query) throws Exception {
        return mockMvc.perform(get("/accounts/" + accountId + "/history" + query)
                .header(HttpHeaders.AUTHORIZATION, authorization));
    }
}
