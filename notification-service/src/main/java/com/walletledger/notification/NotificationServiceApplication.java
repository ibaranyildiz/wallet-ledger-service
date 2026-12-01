package com.walletledger.notification;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// Entry point of the notification service: a separate application with its own database.
// It reads the money movements that the wallet service publishes to Kafka
// and creates a notification for the account that received the money.
@SpringBootApplication
public class NotificationServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationServiceApplication.class, args);
    }
}
