package com.walletledger.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.walletledger.ApiTestBase;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// What happens when the SAME request (same Idempotency-Key) arrives many times at the same moment?
// For example: a mobile app retries quickly because the network is slow.
// Invariant 4 must still hold: the money moves only once.
class IdempotencyConcurrencyTest extends ApiTestBase {

    @Autowired
    private LedgerService ledgerService;

    // A transfer locks both accounts before it looks for the key.
    // So the 10 requests wait in line: the first one moves the money, and each of the
    // other 9 finds its key afterwards and gets the same transfer back. No errors at all.
    @Test
    void sameTransferTenTimesAtTheSameMoment_movesMoneyOnce() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startGate = new CountDownLatch(1);
        // The ids of the transfers the threads got back. A Set keeps each id only once.
        Set<Long> returnedTransferIds = ConcurrentHashMap.newKeySet();

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                startGate.await();
                Transfer transfer = ledgerService.transfer(userId, ayse, mehmet, new BigDecimal("30.00"), "same-transfer");
                returnedTransferIds.add(transfer.getId());
                return null;
            }));
        }

        startGate.countDown();
        executor.shutdown();
        assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        // get() throws if any thread failed: all 10 must succeed.
        for (Future<?> future : futures) {
            future.get();
        }

        assertThat(returnedTransferIds).hasSize(1);
        assertThat(balanceOf(ayse)).isEqualByComparingTo("70.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("30.00");
    }

    // A deposit takes no lock, so here several requests can pass the "is the key already
    // used?" check at the same time. Then the UNIQUE constraint in the database decides:
    // one insert wins, the others are rolled back with IdempotencyKeyConflictException (409).
    @Test
    void sameDepositTenTimesAtTheSameMoment_movesMoneyOnce() throws Exception {
        Long ayse = createAccount("Ayse");

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startGate = new CountDownLatch(1);
        Set<Long> returnedTransferIds = ConcurrentHashMap.newKeySet();
        AtomicInteger conflicts = new AtomicInteger();

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                startGate.await();
                try {
                    Transfer transfer = ledgerService.deposit(userId, ayse, new BigDecimal("100.00"), "same-deposit");
                    returnedTransferIds.add(transfer.getId());
                } catch (IdempotencyKeyConflictException exception) {
                    conflicts.incrementAndGet();
                }
                return null;
            }));
        }

        startGate.countDown();
        executor.shutdown();
        assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        // get() throws if a thread failed with anything other than IdempotencyKeyConflictException.
        for (Future<?> future : futures) {
            future.get();
        }

        // Every thread that succeeded got the same transfer; the others got a conflict.
        assertThat(returnedTransferIds).hasSize(1);
        assertThat(conflicts.get()).isLessThan(threadCount);
        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");

        // A retry after the race simply returns the transfer that won.
        Transfer retried = ledgerService.deposit(userId, ayse, new BigDecimal("100.00"), "same-deposit");
        assertThat(returnedTransferIds).containsExactly(retried.getId());
        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
    }
}
