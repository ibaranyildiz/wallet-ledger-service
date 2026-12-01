package com.walletledger.outbox;

import static org.awaitility.Awaitility.await;

import com.walletledger.TestcontainersConfiguration;
import com.walletledger.account.AccountService;
import com.walletledger.ledger.LedgerService;
import com.walletledger.ledger.Transfer;
import com.walletledger.user.AuthService;
import com.walletledger.user.User;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

// The normal application, where nobody calls the publisher: @Scheduled must run it by itself.
// (The tests that extend ApiTestBase switch the scheduler off; this one keeps the default.)
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OutboxSchedulingTest {

    @Autowired
    private AuthService authService;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void scheduledPublisher_sendsANewEventWithinAFewSeconds() {
        User user = authService.register("user_" + UUID.randomUUID().toString().substring(0, 8), "password123");
        Long accountId = accountService.createAccount("Ayse", user.getId()).getId();

        Transfer deposit = ledgerService.deposit(user.getId(), accountId, new BigDecimal("10.00"),
                UUID.randomUUID().toString());

        await().atMost(Duration.ofSeconds(10)).until(() -> jdbcTemplate.queryForObject(
                "SELECT published_at IS NOT NULL FROM outbox_events WHERE transfer_id = ?",
                Boolean.class, deposit.getId()));
    }
}
