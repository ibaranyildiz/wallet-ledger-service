package com.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.walletledger.ApiTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

// Invariant 4: the same Idempotency-Key moves money at most once.
// The requests here are sent one after another. Requests at the same moment are
// tested in IdempotencyConcurrencyTest.
class IdempotencyApiTest extends ApiTestBase {

    @Test
    void deposit_sentTwiceWithTheSameKey_movesMoneyOnce_andReturnsTheSameResponse() throws Exception {
        Long ayse = createAccount("Ayse");

        String first = depositWithKey(ayse, "100.00", "deposit-key-1")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String second = depositWithKey(ayse, "100.00", "deposit-key-1")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);
        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
        assertThat(transferCountWithKey("deposit-key-1")).isEqualTo(1);
    }

    @Test
    void transfer_sentTwiceWithTheSameKey_movesMoneyOnce_andReturnsTheSameResponse() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        String first = transferWithKey(ayse, mehmet, "30.00", "transfer-key-1")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String second = transferWithKey(ayse, mehmet, "30.00", "transfer-key-1")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);
        assertThat(balanceOf(ayse)).isEqualByComparingTo("70.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("30.00");
        assertThat(transferCountWithKey("transfer-key-1")).isEqualTo(1);
    }

    // The first request spent the whole balance. The repeated request must get the first
    // result back, not "insufficient funds": the client would think the transfer failed.
    @Test
    void transfer_repeatedAfterItSpentTheWholeBalance_stillReturnsTheFirstResult() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        transferWithKey(ayse, mehmet, "100.00", "transfer-key-2").andExpect(status().isCreated());
        transferWithKey(ayse, mehmet, "100.00", "transfer-key-2").andExpect(status().isCreated());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("0.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("100.00");
    }

    // 100.5 and 100.50 are the same amount, so this is the same request.
    @Test
    void deposit_sameAmountWrittenDifferently_isTheSameRequest() throws Exception {
        Long ayse = createAccount("Ayse");

        depositWithKey(ayse, "100.5", "deposit-key-2").andExpect(status().isCreated());
        depositWithKey(ayse, "100.50", "deposit-key-2").andExpect(status().isCreated());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.50");
    }

    @Test
    void sameKey_withADifferentAmount_returns422_andNothingMoves() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");
        transferWithKey(ayse, mehmet, "30.00", "transfer-key-3").andExpect(status().isCreated());

        transferWithKey(ayse, mehmet, "40.00", "transfer-key-3")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail")
                        .value("Idempotency-Key transfer-key-3 was already used for a different request"));

        assertThat(balanceOf(ayse)).isEqualByComparingTo("70.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("30.00");
    }

    @Test
    void sameKey_withADifferentReceiver_returns422() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        Long zeynep = createAccount("Zeynep");
        deposit(ayse, "100.00");
        transferWithKey(ayse, mehmet, "30.00", "transfer-key-4").andExpect(status().isCreated());

        transferWithKey(ayse, zeynep, "30.00", "transfer-key-4").andExpect(status().isUnprocessableContent());

        assertThat(balanceOf(zeynep)).isEqualByComparingTo("0.00");
    }

    @Test
    void depositKey_reusedForATransfer_returns422() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        depositWithKey(ayse, "100.00", "shared-key").andExpect(status().isCreated());

        transferWithKey(ayse, mehmet, "100.00", "shared-key").andExpect(status().isUnprocessableContent());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
    }

    // A failed request saves nothing, not even its key. So the client can fix the
    // problem (here: add money) and retry with the same key.
    @Test
    void failedRequest_doesNotUseUpTheKey() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");

        transferWithKey(ayse, mehmet, "50.00", "transfer-key-5").andExpect(status().isUnprocessableContent());
        deposit(ayse, "50.00");
        transferWithKey(ayse, mehmet, "50.00", "transfer-key-5").andExpect(status().isCreated());

        assertThat(balanceOf(mehmet)).isEqualByComparingTo("50.00");
    }

    @Test
    void deposit_withoutKey_returns400_andNothingMoves() throws Exception {
        Long ayse = createAccount("Ayse");

        mockMvc.perform(post("/accounts/" + ayse + "/deposits")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 100.00}"))
                .andExpect(status().isBadRequest());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("0.00");
    }

    @Test
    void transfer_withoutKey_returns400_andNothingMoves() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        mockMvc.perform(post("/transfers")
                        .header(HttpHeaders.AUTHORIZATION, authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\": " + ayse + ", \"toAccountId\": " + mehmet
                                + ", \"amount\": 10.00}"))
                .andExpect(status().isBadRequest());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
    }

    @Test
    void blankKey_returns400_andNothingMoves() throws Exception {
        Long ayse = createAccount("Ayse");

        depositWithKey(ayse, "100.00", " ").andExpect(status().isBadRequest());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("0.00");
    }

    // The column idempotency_key is VARCHAR(100).
    @Test
    void keyLongerThan100Characters_returns400_andNothingMoves() throws Exception {
        Long ayse = createAccount("Ayse");

        depositWithKey(ayse, "100.00", "k".repeat(101)).andExpect(status().isBadRequest());

        assertThat(balanceOf(ayse)).isEqualByComparingTo("0.00");
    }

    private ResultActions depositWithKey(Long accountId, String amount, String key) throws Exception {
        return mockMvc.perform(post("/accounts/" + accountId + "/deposits")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": " + amount + "}"));
    }

    private ResultActions transferWithKey(Long fromAccountId, Long toAccountId, String amount, String key)
            throws Exception {
        return mockMvc.perform(post("/transfers")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\": " + fromAccountId
                        + ", \"toAccountId\": " + toAccountId
                        + ", \"amount\": " + amount + "}"));
    }

    private Integer transferCountWithKey(String key) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM transfers WHERE idempotency_key = ?", Integer.class, key);
    }
}
