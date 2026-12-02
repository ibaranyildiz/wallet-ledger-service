package com.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletledger.ApiTestBase;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

// The reconciliation job must find nothing in correct data, and must find each kind of broken data.
//
// Broken data is a problem for a test: the ledger is append-only, so a wrong entry could never be
// deleted again, and it would break the other tests. So every "broken" test writes its bad rows inside
// a transaction, runs the job inside the SAME transaction (where the rows are visible), and then rolls
// the transaction back. Nothing is ever committed.
class ReconciliationJobTest extends ApiTestBase {

    @Autowired
    private ReconciliationJob reconciliationJob;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void correctData_hasNoProblems() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");
        transfer(ayse, mehmet, "30.00");

        Map<String, Long> problems = reconciliationJob.run();

        assertThat(problems).containsOnly(
                Map.entry("ledger_total", 0L),
                Map.entry("transfer_entries", 0L),
                Map.entry("negative_balance", 0L),
                Map.entry("missing_event", 0L));
        assertThat(problemsMetric("negative_balance")).isZero();
    }

    // One extra entry: money appears from nowhere.
    @Test
    void extraEntry_isFoundByTheLedgerTotalAndTheTransferCheck() throws Exception {
        Long ayse = createAccount("Ayse");
        String json = deposit(ayse, "100.00").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        Integer depositId = JsonPath.read(json, "$.id");

        Map<String, Long> problems = runOnBrokenDataAndRollBack(() -> jdbcTemplate.update(
                "INSERT INTO ledger_entries (transfer_id, account_id, amount) VALUES (?, ?, 5.00)", depositId, ayse));

        assertThat(problems.get("ledger_total")).isEqualTo(1);
        assertThat(problems.get("transfer_entries")).isEqualTo(1);
    }

    // The entries add up to zero, but the money went to the wrong account.
    // The ledger total cannot see this; only the transfer-by-transfer check can.
    @Test
    void entryOnTheWrongAccount_isFoundOnlyByTheTransferCheck() throws Exception {
        Long ayse = createAccount("Ayse");
        Long stranger = createAccount("Stranger");

        Map<String, Long> problems = runOnBrokenDataAndRollBack(() -> {
            Long transferId = insertTransferWithEvent(externalAccountId(), ayse, "10.00");
            jdbcTemplate.update("INSERT INTO ledger_entries (transfer_id, account_id, amount) VALUES (?, ?, -10.00)",
                    transferId, externalAccountId());
            // Should be ayse, but the entry is on someone else's account.
            jdbcTemplate.update("INSERT INTO ledger_entries (transfer_id, account_id, amount) VALUES (?, ?, 10.00)",
                    transferId, stranger);
        });

        assertThat(problems).containsOnly(
                Map.entry("ledger_total", 0L),
                Map.entry("transfer_entries", 1L),
                Map.entry("negative_balance", 0L),
                Map.entry("missing_event", 0L));
    }

    // A correct-looking transfer that takes more than the sender has.
    @Test
    void userAccountBelowZero_isFound_andShownInTheMetric() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");

        Map<String, Long> problems = runOnBrokenDataAndRollBack(() -> {
            Long transferId = insertTransferWithEvent(ayse, mehmet, "50.00");
            jdbcTemplate.update("INSERT INTO ledger_entries (transfer_id, account_id, amount) VALUES (?, ?, -50.00)",
                    transferId, ayse);
            jdbcTemplate.update("INSERT INTO ledger_entries (transfer_id, account_id, amount) VALUES (?, ?, 50.00)",
                    transferId, mehmet);
        });

        assertThat(problems).containsOnly(
                Map.entry("ledger_total", 0L),
                Map.entry("transfer_entries", 0L),
                Map.entry("negative_balance", 1L),
                Map.entry("missing_event", 0L));
        assertThat(problemsMetric("negative_balance")).isEqualTo(1);

        // The next run on correct data sets the metric back to 0.
        reconciliationJob.run();
        assertThat(problemsMetric("negative_balance")).isZero();
    }

    // A correct transfer whose event for other services was never written.
    @Test
    void transferWithoutOutboxEvent_isFound() throws Exception {
        Long ayse = createAccount("Ayse");

        Map<String, Long> problems = runOnBrokenDataAndRollBack(() -> {
            Long transferId = jdbcTemplate.queryForObject("""
                    INSERT INTO transfers (type, from_account_id, to_account_id, amount, idempotency_key)
                    VALUES ('DEPOSIT', ?, ?, 20.00, ?) RETURNING id
                    """, Long.class, externalAccountId(), ayse, UUID.randomUUID().toString());
            jdbcTemplate.update("INSERT INTO ledger_entries (transfer_id, account_id, amount) VALUES (?, ?, -20.00)",
                    transferId, externalAccountId());
            jdbcTemplate.update("INSERT INTO ledger_entries (transfer_id, account_id, amount) VALUES (?, ?, 20.00)",
                    transferId, ayse);
        });

        assertThat(problems).containsOnly(
                Map.entry("ledger_total", 0L),
                Map.entry("transfer_entries", 0L),
                Map.entry("negative_balance", 0L),
                Map.entry("missing_event", 1L));
    }

    // Writes the bad rows, runs the job in the same transaction, then rolls everything back.
    private Map<String, Long> runOnBrokenDataAndRollBack(Runnable writeBrokenData) {
        return transactionTemplate.execute(transaction -> {
            writeBrokenData.run();
            Map<String, Long> problems = reconciliationJob.run();
            transaction.setRollbackOnly();
            return problems;
        });
    }

    // A transfer row with its outbox event, but without ledger entries (the test adds those).
    private Long insertTransferWithEvent(Long fromAccountId, Long toAccountId, String amount) {
        Long transferId = jdbcTemplate.queryForObject("""
                INSERT INTO transfers (type, from_account_id, to_account_id, amount, idempotency_key)
                VALUES ('TRANSFER', ?, ?, ?::numeric, ?) RETURNING id
                """, Long.class, fromAccountId, toAccountId, amount, UUID.randomUUID().toString());
        jdbcTemplate.update("INSERT INTO outbox_events (transfer_id, payload) VALUES (?, '{}')", transferId);
        return transferId;
    }

    private double problemsMetric(String check) {
        return meterRegistry.get("wallet.reconciliation.problems").tag("check", check).gauge().value();
    }
}
