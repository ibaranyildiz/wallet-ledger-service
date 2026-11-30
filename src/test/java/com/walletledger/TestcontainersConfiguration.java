package com.walletledger;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

// Starts a real PostgreSQL database in a Docker container for the tests.
// @ServiceConnection gives the container's URL, username and password to Spring,
// so we do not need to write any datasource settings for the tests.
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        // A fixed version, so every run uses the same database.
        return new PostgreSQLContainer(DockerImageName.parse("postgres:18-alpine"));
    }
}
