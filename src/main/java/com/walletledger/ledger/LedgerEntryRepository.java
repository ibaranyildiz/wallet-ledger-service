package com.walletledger.ledger;

import java.math.BigDecimal;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

    // The balance of an account is the sum of its ledger entries.
    // This is plain SQL (nativeQuery), so what runs in the database is exactly what you read here.
    // COALESCE turns "no entries yet" (SUM gives NULL) into 0.00.
    @Query(value = "SELECT COALESCE(SUM(amount), 0.00) FROM ledger_entries WHERE account_id = :accountId",
            nativeQuery = true)
    BigDecimal sumAmountByAccountId(@Param("accountId") Long accountId);

    // The history of an account: its ledger entries joined with their transfers, newest first.
    // The counterparty is "the other account of the transfer": if our account sent the money,
    // it is the receiver, otherwise it is the sender.
    // Spring adds LIMIT and OFFSET from the Pageable, so the database returns only one page.
    // The ORDER BY is part of the query on purpose: a page is only meaningful in a fixed order.
    // The count query gives the total number of entries, so the client knows how many pages exist.
    @Query(value = """
            SELECT new com.walletledger.ledger.HistoryEntryResponse(
                e.id, t.id, t.type, e.amount,
                CASE WHEN t.fromAccountId = :accountId THEN t.toAccountId ELSE t.fromAccountId END,
                t.createdAt)
            FROM LedgerEntry e JOIN Transfer t ON t.id = e.transferId
            WHERE e.accountId = :accountId
            ORDER BY e.id DESC
            """,
            countQuery = "SELECT COUNT(e) FROM LedgerEntry e WHERE e.accountId = :accountId")
    Page<HistoryEntryResponse> findHistoryByAccountId(@Param("accountId") Long accountId, Pageable pageable);
}
