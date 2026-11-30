package com.walletledger.ledger;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TransferRepository extends JpaRepository<Transfer, Long> {

    // Spring builds the query from the method name:
    // SELECT * FROM transfers WHERE idempotency_key = ?
    Optional<Transfer> findByIdempotencyKey(String idempotencyKey);
}
