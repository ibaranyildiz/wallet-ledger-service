package com.walletledger;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// Entry point of the application.
// @SpringBootApplication tells Spring to scan this package (and sub-packages)
// for controllers, services and repositories, and to configure them automatically.
@SpringBootApplication
public class WalletLedgerServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(WalletLedgerServiceApplication.class, args);
    }
}
