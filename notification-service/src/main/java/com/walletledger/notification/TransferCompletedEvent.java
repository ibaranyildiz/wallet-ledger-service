package com.walletledger.notification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

// One message from the Kafka topic "wallet.transfers", as the wallet service writes it.
//
// This is a copy of the wallet service's class, on purpose: the two services share no code.
// The JSON message is the contract between them. Fields that the wallet service adds later are
// ignored here, so the wallet can add information without breaking this service.
// type is plain text ("DEPOSIT" or "TRANSFER") instead of an enum, for the same reason.
public record TransferCompletedEvent(
        UUID eventId,
        Long transferId,
        String type,
        Long fromAccountId,
        Long toAccountId,
        BigDecimal amount,
        Instant createdAt) {
}
