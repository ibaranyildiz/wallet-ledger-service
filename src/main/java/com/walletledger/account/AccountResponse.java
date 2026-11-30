package com.walletledger.account;

import java.math.BigDecimal;
import java.time.Instant;

// What the API sends back. We do not return the Account entity directly,
// so the database model and the API can change independently.
// The balance is not stored on the account; the caller calculates it from the ledger.
public record AccountResponse(
        Long id,
        String ownerName,
        AccountType type,
        BigDecimal balance,
        Instant createdAt) {

    public static AccountResponse from(Account account, BigDecimal balance) {
        return new AccountResponse(
                account.getId(),
                account.getOwnerName(),
                account.getType(),
                balance,
                account.getCreatedAt());
    }
}
