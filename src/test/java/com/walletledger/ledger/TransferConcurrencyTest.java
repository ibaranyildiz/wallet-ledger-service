package com.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.walletledger.ApiTestBase;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Disabled;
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
    @Disabled("Fails on purpose: transfer() has no locking yet. Fixed and enabled in step 5.")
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
                    ledgerService.transfer(sender, receiver, new BigDecimal("100.00"));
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
}
