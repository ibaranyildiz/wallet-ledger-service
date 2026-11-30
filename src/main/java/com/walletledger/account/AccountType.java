package com.walletledger.account;

// USER accounts belong to customers and can never go below zero.
// EXTERNAL is the single system account that stands for the outside world.
public enum AccountType {
    USER,
    EXTERNAL
}
