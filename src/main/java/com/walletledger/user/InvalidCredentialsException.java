package com.walletledger.user;

// Thrown for a wrong password AND for an unknown username, with the same message.
// The answer does not say which of the two was wrong, so guessing gets no extra hint.
public class InvalidCredentialsException extends RuntimeException {

    public InvalidCredentialsException() {
        super("Invalid username or password");
    }
}
