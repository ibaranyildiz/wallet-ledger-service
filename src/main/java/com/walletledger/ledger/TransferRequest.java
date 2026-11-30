package com.walletledger.ledger;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

// The JSON body of POST /transfers, for example:
// {"fromAccountId": 2, "toAccountId": 3, "amount": 25.00}
public record TransferRequest(
        @NotNull Long fromAccountId,
        @NotNull Long toAccountId,
        @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount) {
}
