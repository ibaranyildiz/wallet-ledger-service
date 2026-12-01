package com.walletledger.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// Switches on @Scheduled, so OutboxPublisher runs by itself every half second.
//
// Most tests switch it off (wallet.outbox.scheduling-enabled=false) and call the publisher
// themselves, so they decide exactly when events are sent. Without the property it is on.
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "wallet.outbox.scheduling-enabled", matchIfMissing = true)
public class SchedulingConfig {
}
