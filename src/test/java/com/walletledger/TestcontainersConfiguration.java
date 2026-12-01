package com.walletledger;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

// Starts a real PostgreSQL database and a real Kafka in Docker containers for the tests.
// @ServiceConnection gives each container's address (and the database's username and password)
// to Spring, so we do not need to write any connection settings for the tests.
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        // A fixed version, so every run uses the same database.
        return new PostgreSQLContainer(DockerImageName.parse("postgres:18-alpine"));
    }

    // The same Kafka image as in docker-compose.yml. It runs in KRaft mode: one container,
    // no ZooKeeper. Like in docker-compose.yml, Kafka gets 256 MB of memory instead of its default 1 GB:
    // the tests start up to three of these containers, and in a small Docker VM they did not fit.
    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"))
                .withEnv("KAFKA_HEAP_OPTS", "-Xms256m -Xmx256m");
    }
}
