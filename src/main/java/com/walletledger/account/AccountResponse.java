package com.walletledger.account;

import java.time.OffsetDateTime;

// What the API sends back. We do not return the Account entity directly,
// so the database model and the API can change independently.
public record AccountResponse(
        Long id,
        String ownerName,
        AccountType type,
        OffsetDateTime createdAt) {

    public static AccountResponse from(Account account) {
        return new AccountResponse(
                account.getId(),
                account.getOwnerName(),
                account.getType(),
                account.getCreatedAt());
    }
}
