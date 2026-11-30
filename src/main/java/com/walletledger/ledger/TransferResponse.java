package com.walletledger.ledger;

import java.math.BigDecimal;
import java.time.Instant;

// What the API sends back after a deposit (and, from step 4, after a transfer).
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
