package com.walletledger.ledger;

import java.math.BigDecimal;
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
}
