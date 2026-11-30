package com.walletledger.ledger;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

// The JSON body of POST /accounts/{accountId}/deposits, for example {"amount": 100.50}.
// @Digits matches the database column NUMERIC(19,2): at most 17 digits before
// the decimal point and 2 after it. So 10.555 is rejected instead of silently rounded.
public record DepositRequest(
        @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount) {
}
