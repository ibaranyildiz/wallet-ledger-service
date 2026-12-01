package com.walletledger.outbox;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    // The oldest events that are not sent yet, at most "limit" of them, locked for this transaction.
    //
    // FOR UPDATE: the rows stay locked until our transaction ends, so nobody else sends them meanwhile.
    // SKIP LOCKED: rows that someone else has already locked are skipped instead of waited for.
    // If two copies of the application run at the same time, each one takes different events,
    // and neither of them waits for the other.
    //
    // A native (plain SQL) query, because JPQL has no SKIP LOCKED.
    @Query(value = """
            SELECT * FROM outbox_events
            WHERE published_at IS NULL
            ORDER BY id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> findUnpublishedForUpdate(@Param("limit") int limit);

    // How many events are still waiting to be sent (for the wallet_outbox_pending metric).
    // Spring builds the query from the method name: SELECT count(*) ... WHERE published_at IS NULL
    long countByPublishedAtIsNull();
}
