package com.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.walletledger.ApiTestBase;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// What happens when many transfers run at the same time?
class TransferConcurrencyTest extends ApiTestBase {

    @Autowired
    private LedgerService ledgerService;

    // The sender has 100.00. Ten threads each try to send the whole 100.00 at the same moment.
    // Correct behaviour: exactly one transfer succeeds, nine are rejected, the balance ends at 0.00.
    //
    // Without locking this test FAILS: several threads read "balance = 100.00" before any of
    // them has written, so several pass the check and the sender ends far below zero.
    // This is called a race condition (more exactly: check-then-act).
    // It was disabled in step 4 and passes since step 5, because transfer() locks the accounts.
    @Test
    void tenTransfersAtTheSameTime_onlyOneCanSpendTheBalance() throws Exception {
        Long sender = createAccount("Sender");
        Long receiver = createAccount("Receiver");
        deposit(sender, "100.00");

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        // All threads wait at this gate, then start together when we open it.
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                startGate.await();
                try {
                    ledgerService.transfer(userId, sender, receiver, new BigDecimal("100.00"), UUID.randomUUID().toString());
                    succeeded.incrementAndGet();
                } catch (InsufficientFundsException exception) {
                    rejected.incrementAndGet();
                }
                return null;
            }));
        }

        startGate.countDown();
        executor.shutdown();
        assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        // get() throws if a thread failed with anything other than InsufficientFundsException.
        for (Future<?> future : futures) {
            future.get();
        }

        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(rejected.get()).isEqualTo(9);
        assertThat(balanceOf(sender)).isEqualByComparingTo("0.00");
        assertThat(balanceOf(receiver)).isEqualByComparingTo("100.00");
    }

    // Ayse and Mehmet send money to each other at the same moment, many times.
    // Correct behaviour: every transfer succeeds and nobody waits forever.
    //
    // If transfer() locked "sender first, then receiver", this test would FAIL:
    // an Ayse->Mehmet transfer holds Ayse and waits for Mehmet, while a Mehmet->Ayse transfer
    // holds Mehmet and waits for Ayse. That is a deadlock. PostgreSQL notices it after one
    // second and cancels one of the two transfers with the error "deadlock detected".
    // Locking the smaller account id first prevents it.
    @Test
    void transfersInOppositeDirectionsAtTheSameTime_doNotDeadlock() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "1000.00");
        deposit(mehmet, "1000.00");

        int threadCount = 10;
        int transfersPerThread = 20;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startGate = new CountDownLatch(1);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            // Even threads send Ayse->Mehmet, odd threads send Mehmet->Ayse.
            Long from = (i % 2 == 0) ? ayse : mehmet;
            Long to = (i % 2 == 0) ? mehmet : ayse;
            futures.add(executor.submit(() -> {
                startGate.await();
                for (int j = 0; j < transfersPerThread; j++) {
                    ledgerService.transfer(userId, from, to, new BigDecimal("1.00"), UUID.randomUUID().toString());
                }
                return null;
            }));
        }

        startGate.countDown();
        executor.shutdown();
        assertThat(executor.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
        // get() throws if a transfer failed, for example with "deadlock detected".
        for (Future<?> future : futures) {
            future.get();
        }

        // 100 transfers of 1.00 went each way, so both balances are back where they started.
        Integer transferCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM transfers WHERE type = 'TRANSFER' AND from_account_id IN (?, ?)",
                Integer.class, ayse, mehmet);
        assertThat(transferCount).isEqualTo(threadCount * transfersPerThread);
        assertThat(balanceOf(ayse)).isEqualByComparingTo("1000.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("1000.00");
    }
}
