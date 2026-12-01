package com.walletledger.ledger;

import java.math.BigDecimal;
import java.time.Instant;

// One line of an account's history, like one line of a bank statement.
// amount is negative when money left the account and positive when money arrived.
// counterpartyAccountId is the account on the other side (for a deposit: the EXTERNAL account).
public record HistoryEntryResponse(
        Long entryId,
        Long transferId,
        TransferType type,
        BigDecimal amount,
        Long counterpartyAccountId,
        Instant createdAt) {
}
