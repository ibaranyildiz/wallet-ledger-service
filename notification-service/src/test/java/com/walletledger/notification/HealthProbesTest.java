package com.walletledger.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

// The two health answers that the Kubernetes probes call (see k8s/notification-service.yaml).
// This test starts a real web server on a free port, because Kubernetes calls them over HTTP.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class HealthProbesTest {

    @LocalServerPort
    private int port;

    // A client that returns every response, also 404, instead of throwing an exception.
    private final RestClient restClient = RestClient.builder()
            .defaultStatusHandler(status -> true, (request, response) -> { })
            .build();

    @Test
    void livenessProbeIsUp() {
        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + port + "/actuator/health/liveness")
                .retrieve().toEntity(String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void readinessProbeIsUp() {
        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + port + "/actuator/health/readiness")
                .retrieve().toEntity(String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }
}
