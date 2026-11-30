package com.walletledger.ledger;

// Thrown when a money movement is not allowed by the business rules
// (for example a deposit into the EXTERNAL account). Turned into HTTP 400.
public class InvalidTransferException extends RuntimeException {

    public InvalidTransferException(String message) {
        super(message);
    }
}
