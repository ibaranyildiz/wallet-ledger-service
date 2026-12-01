package com.walletledger.account;

// The account exists, but it belongs to another user.
public class AccountAccessDeniedException extends RuntimeException {

    public AccountAccessDeniedException(Long accountId) {
        super("Account " + accountId + " belongs to another user");
    }
}
