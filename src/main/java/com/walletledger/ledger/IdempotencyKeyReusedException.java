package com.walletledger.ledger;

// Thrown when a client sends an Idempotency-Key that was already used for a DIFFERENT request
// (another amount, other accounts, or a deposit key reused for a transfer).
// That is a client mistake, so we refuse it instead of guessing. Turned into HTTP 422.
public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException(String idempotencyKey) {
        super("Idempotency-Key " + idempotencyKey + " was already used for a different request");
    }
}
