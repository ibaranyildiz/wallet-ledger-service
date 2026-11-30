package com.walletledger.ledger;

import java.math.BigDecimal;
import java.time.Instant;

// What the API sends back after a deposit or a transfer.
// A repeated request with the same Idempotency-Key gets exactly the same response.
public record TransferResponse(
        Long id,
        TransferType type,
        Long fromAccountId,
        Long toAccountId,
        BigDecimal amount,
        Instant createdAt) {

    public static TransferResponse from(Transfer transfer) {
        return new TransferResponse(
                transfer.getId(),
                transfer.getType(),
                transfer.getFromAccountId(),
                transfer.getToAccountId(),
                transfer.getAmount(),
                transfer.getCreatedAt());
    }
}
