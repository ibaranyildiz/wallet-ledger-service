package com.walletledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

// Metrics, health checks and request ids.
//
// Unlike the other API tests, this one starts a real web server (RANDOM_PORT), because the
// Actuator endpoints live on a second port (management.server.port), and MockMvc only knows
// the main application. "management.server.port=0" picks a free port for the test.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
@Import(TestcontainersConfiguration.class)
class ObservabilityTest {

    @LocalServerPort
    private int port;

    @LocalManagementPort
    private int managementPort;

    @Autowired
    private MeterRegistry meterRegistry;

    // A client that returns every response, also 4xx and 5xx, instead of throwing an exception.
    private final RestClient restClient = RestClient.builder()
            .defaultStatusHandler(status -> true, (request, response) -> { })
            .build();

    @Test
    void healthIsUpOnTheManagementPort() {
        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + managementPort + "/actuator/health")
                .retrieve().toEntity(String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void prometheusMetricsAreOnTheManagementPort() {
        // One API request first, so there is at least one HTTP request metric to show.
        restClient.get().uri("http://localhost:" + port + "/accounts/1").retrieve().toBodilessEntity();

        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + managementPort + "/actuator/prometheus")
                .retrieve().toEntity(String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody())
                .contains("http_server_requests_seconds_bucket")
                .contains("hikaricp_connections_active")
                .contains("jvm_memory_used_bytes");
    }

    @Test
    void actuatorIsNotReachableOnThePublicPort() {
        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + port + "/actuator/prometheus")
                .retrieve().toEntity(String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void endpointsThatAreNotExposedAreNotReachable() {
        // "env" would show configuration values, so it must stay hidden even on the private port.
        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + managementPort + "/actuator/env")
                .retrieve().toEntity(String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(404);
    }

    // This test class picks its own management port (see the annotation above), so the tests
    // above would still pass if application.properties forgot to separate the ports.
    // This one checks the real configuration that runs in Docker.
    @Test
    void applicationPropertiesKeepActuatorOnItsOwnPort() throws IOException {
        Properties properties = PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));

        assertThat(properties.getProperty("management.server.port")).isEqualTo("8081");
        assertThat(properties.getProperty("management.endpoints.web.exposure.include")).isEqualTo("health,prometheus");
    }

    @Test
    void transferCounterSeparatesNewMovementsFromRepeatedRequests() {
        String accountJson = restClient.post()
                .uri("http://localhost:" + port + "/accounts")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"ownerName\": \"Metrics\"}")
                .retrieve().body(String.class);
        Integer accountId = JsonPath.read(accountJson, "$.id");
        double createdBefore = transferCount("created");
        double replayedBefore = transferCount("replayed");

        // The same deposit twice with the same key: money moves once, the second one is a replay.
        String idempotencyKey = UUID.randomUUID().toString();
        assertThat(deposit(accountId, idempotencyKey).getStatusCode().value()).isEqualTo(201);
        assertThat(deposit(accountId, idempotencyKey).getStatusCode().value()).isEqualTo(201);

        assertThat(transferCount("created")).isEqualTo(createdBefore + 1);
        assertThat(transferCount("replayed")).isEqualTo(replayedBefore + 1);

        String metrics = restClient.get()
                .uri("http://localhost:" + managementPort + "/actuator/prometheus")
                .retrieve().body(String.class);
        assertThat(metrics).contains("wallet_transfers_total{outcome=\"replayed\",type=\"DEPOSIT\"}");
    }

    @Test
    void everyResponseGetsANewRequestId() {
        String first = getAccountOne(null).getHeaders().getFirst(RequestIdFilter.HEADER);
        String second = getAccountOne(null).getHeaders().getFirst(RequestIdFilter.HEADER);

        assertThat(first).isNotBlank();
        assertThat(second).isNotBlank();
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void validRequestIdFromTheCallerIsKept() {
        ResponseEntity<String> response = getAccountOne("gateway-123-abc");

        assertThat(response.getHeaders().getFirst(RequestIdFilter.HEADER)).isEqualTo("gateway-123-abc");
    }

    @Test
    void unsafeRequestIdFromTheCallerIsReplaced() {
        // Spaces and other characters could be used to fake log lines, so this id is not trusted.
        ResponseEntity<String> response = getAccountOne("abc def<script>");

        String requestId = response.getHeaders().getFirst(RequestIdFilter.HEADER);
        assertThat(requestId).isNotEqualTo("abc def<script>");
        assertThat(requestId).matches("[A-Za-z0-9-]{1,64}");
    }

    private ResponseEntity<String> getAccountOne(String requestId) {
        RestClient.RequestHeadersSpec<?> request = restClient.get().uri("http://localhost:" + port + "/accounts/1");
        if (requestId != null) {
            request.header(RequestIdFilter.HEADER, requestId);
        }
        return request.retrieve().toEntity(String.class);
    }

    private ResponseEntity<String> deposit(Integer accountId, String idempotencyKey) {
        return restClient.post()
                .uri("http://localhost:" + port + "/accounts/" + accountId + "/deposits")
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"amount\": 10.00}")
                .retrieve().toEntity(String.class);
    }

    private double transferCount(String outcome) {
        return meterRegistry.counter("wallet.transfers", "type", "DEPOSIT", "outcome", outcome).count();
    }
}
