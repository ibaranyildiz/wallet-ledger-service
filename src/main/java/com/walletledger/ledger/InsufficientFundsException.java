package com.walletledger.ledger;

// Thrown when the sender does not have enough money. Turned into HTTP 422.
public class InsufficientFundsException extends RuntimeException {

    public InsufficientFundsException(Long accountId) {
        super("Insufficient funds in account " + accountId);
    }
}
