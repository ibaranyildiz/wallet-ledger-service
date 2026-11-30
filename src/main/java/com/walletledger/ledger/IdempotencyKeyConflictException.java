package com.walletledger.ledger;

// Thrown when two requests with the same Idempotency-Key arrive at the same moment
// and the other one was saved first (the database's unique constraint refused ours).
// Nothing was moved by this request. Turned into HTTP 409; the client can simply retry.
public class IdempotencyKeyConflictException extends RuntimeException {

    public IdempotencyKeyConflictException(String idempotencyKey) {
        super("Another request with Idempotency-Key " + idempotencyKey
                + " was processed at the same time. Retry the request.");
    }
}
