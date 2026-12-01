package com.walletledger;

import org.springframework.boot.SpringApplication;

// Runs the application locally with a PostgreSQL container and a Kafka container, so neither
// has to be installed on the computer. Start it with: ./mvnw spring-boot:test-run
public class TestWalletLedgerServiceApplication {

    public static void main(String[] args) {
        SpringApplication.from(WalletLedgerServiceApplication::main)
                .with(TestcontainersConfiguration.class)
                .run(args);
    }
}
