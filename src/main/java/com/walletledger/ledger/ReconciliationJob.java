package com.walletledger.ledger;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// Reconciliation: every ten minutes the service checks its own data, like a bank's end-of-day check.
//
// The rules are already enforced when money moves (Java checks, locks, database constraints).
// This job is the second line: it looks at the data that is actually stored and counts what breaks a rule.
// That would catch a bug in a future version, a manual change in the database, or a failed migration.
//
// Every check is one SQL query that only reads, and returns how many problems it found (0 = all good).
// The result goes to the log (ERROR if anything was found) and to the metric
// wallet_reconciliation_problems{check="..."}, so an alert can fire.
//
// There is no "does the stored balance match the entries?" check, because no balance is stored:
// a balance is always calculated from the entries, so the two can never disagree.
@Component
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    // 1. Invariant 1 for the whole system: all ledger entries together add up to zero.
    //    Money only moves between accounts, so none can appear or disappear. Returns 1 if broken, else 0.
    private static final String LEDGER_TOTAL_NOT_ZERO = """
            SELECT count(*) FROM (SELECT COALESCE(SUM(amount), 0) AS total FROM ledger_entries) ledger
            WHERE total <> 0
            """;

    // 2. Every transfer has exactly two entries: -amount for the sender and +amount for the receiver.
    //    This compares the "story" (transfers) with the "truth" (ledger_entries), one transfer at a time.
    //    It is stronger than check 1: an entry on the wrong account would still add up to zero overall.
    private static final String TRANSFERS_WITH_WRONG_ENTRIES = """
            SELECT count(*) FROM (
                SELECT t.id
                FROM transfers t
                LEFT JOIN ledger_entries e ON e.transfer_id = t.id
                GROUP BY t.id
                HAVING count(e.id) <> 2
                    OR count(*) FILTER (WHERE e.account_id = t.from_account_id AND e.amount = -t.amount) <> 1
                    OR count(*) FILTER (WHERE e.account_id = t.to_account_id AND e.amount = t.amount) <> 1
            ) wrong_transfers
            """;

    // 3. Invariant 3: no USER account is below zero. (The EXTERNAL account is allowed to be.)
    private static final String USER_ACCOUNTS_BELOW_ZERO = """
            SELECT count(*) FROM (
                SELECT a.id
                FROM accounts a
                JOIN ledger_entries e ON e.account_id = a.id
                WHERE a.type = 'USER'
                GROUP BY a.id
                HAVING SUM(e.amount) < 0
            ) negative_accounts
            """;

    // 4. Every transfer made since the outbox exists (step 11) has its event for other services.
    //    Transfers older than the first event were made before step 11 and never had one, so they are
    //    not counted. If there is no event at all yet (COALESCE ... 0), every transfer is checked:
    //    otherwise a new system whose very first event went missing would never notice it.
    private static final String TRANSFERS_WITHOUT_EVENT = """
            SELECT count(*) FROM transfers t
            WHERE t.id >= COALESCE((SELECT MIN(transfer_id) FROM outbox_events), 0)
              AND NOT EXISTS (SELECT 1 FROM outbox_events o WHERE o.transfer_id = t.id)
            """;

    private final JdbcTemplate jdbcTemplate;

    // The latest result of each check, read by the wallet_reconciliation_problems metric.
    private final Map<String, AtomicLong> latestProblems = new LinkedHashMap<>();

    public ReconciliationJob(JdbcTemplate jdbcTemplate, MeterRegistry meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        for (String check : new String[] {"ledger_total", "transfer_entries", "negative_balance", "missing_event"}) {
            latestProblems.put(check,
                    meterRegistry.gauge("wallet.reconciliation.problems", Tags.of("check", check), new AtomicLong()));
        }
    }

    // First run 30 seconds after startup, then 10 minutes after each run has ended.
    // @Transactional(readOnly = true): the queries only read. If several copies of the application run,
    // each one checks the same data; that is harmless, so no lock is needed.
    // Returns the number of problems per check (the scheduler ignores it; the tests use it).
    @Scheduled(initialDelay = 30, fixedDelay = 600, timeUnit = TimeUnit.SECONDS)
    @Transactional(readOnly = true)
    public Map<String, Long> run() {
        Map<String, Long> problems = new LinkedHashMap<>();
        problems.put("ledger_total", jdbcTemplate.queryForObject(LEDGER_TOTAL_NOT_ZERO, Long.class));
        problems.put("transfer_entries", jdbcTemplate.queryForObject(TRANSFERS_WITH_WRONG_ENTRIES, Long.class));
        problems.put("negative_balance", jdbcTemplate.queryForObject(USER_ACCOUNTS_BELOW_ZERO, Long.class));
        problems.put("missing_event", jdbcTemplate.queryForObject(TRANSFERS_WITHOUT_EVENT, Long.class));

        long total = 0;
        for (Map.Entry<String, Long> problem : problems.entrySet()) {
            latestProblems.get(problem.getKey()).set(problem.getValue());
            total += problem.getValue();
        }

        if (total == 0) {
            log.info("Reconciliation found no problems");
        } else {
            log.error("Reconciliation found {} problems: {}", total, problems);
        }
        return problems;
    }
}
