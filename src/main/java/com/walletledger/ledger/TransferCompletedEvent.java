package com.walletledger.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

// The message other services receive after every money movement (deposit or transfer).
// LedgerService turns it into JSON and stores it in the outbox; OutboxPublisher sends it
// to the Kafka topic "wallet.transfers".
//
// eventId is unique for every event. Kafka may deliver the same message twice
// ("at least once"), so a consumer remembers the eventIds it has handled and skips repeats.
public record TransferCompletedEvent(
        UUID eventId,
        Long transferId,
        TransferType type,
        Long fromAccountId,
        Long toAccountId,
        BigDecimal amount,
        Instant createdAt) {
}
