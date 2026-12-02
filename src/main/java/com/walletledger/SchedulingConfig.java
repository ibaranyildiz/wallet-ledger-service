package com.walletledger;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// Switches on @Scheduled, so the background jobs run by themselves:
// OutboxPublisher (every half second) and ReconciliationJob (every ten minutes).
//
// Most tests switch it off (wallet.scheduling-enabled=false) and call the jobs themselves,
// so they decide exactly when a job runs. Without the property it is on.
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "wallet.scheduling-enabled", matchIfMissing = true)
public class SchedulingConfig {
}
