package com.walletledger.outbox;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

// The Kafka topic that receives an event for every money movement.
@Configuration
public class KafkaTopicConfig {

    public static final String TRANSFERS_TOPIC = "wallet.transfers";

    // At startup Spring creates this topic in Kafka if it does not exist yet.
    // 3 partitions: up to 3 consumers of the same group can read in parallel.
    // 1 replica: there is only one Kafka broker here. A real cluster would keep 3 copies of every message.
    @Bean
    public NewTopic transfersTopic() {
        return TopicBuilder.name(TRANSFERS_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }
}
