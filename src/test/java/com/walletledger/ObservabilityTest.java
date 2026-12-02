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
import org.springframework.http.HttpHeaders;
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

    // Kubernetes calls these two without a token (see k8s/wallet.yaml). If Spring Security asked for
    // a token (401), Kubernetes would think the application is broken and restart it again and again.
    @Test
    void livenessProbeIsUpWithoutAToken() {
        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + managementPort + "/actuator/health/liveness")
                .retrieve().toEntity(String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void readinessProbeIsUpWithoutAToken() {
        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + managementPort + "/actuator/health/readiness")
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
                .contains("jvm_memory_used_bytes")
                .contains("wallet_outbox_pending");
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
        // Without a token Spring Security would already answer 401, so we send a valid token:
        // the 404 then proves that the endpoint does not exist at all.
        ResponseEntity<String> response = restClient.get()
                .uri("http://localhost:" + managementPort + "/actuator/env")
                .header(HttpHeaders.AUTHORIZATION, logInNewUser())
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
        String authorization = logInNewUser();
        String accountJson = restClient.post()
                .uri("http://localhost:" + port + "/accounts")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"ownerName\": \"Metrics\"}")
                .retrieve().body(String.class);
        Integer accountId = JsonPath.read(accountJson, "$.id");
        double createdBefore = transferCount("created");
        double replayedBefore = transferCount("replayed");

        // The same deposit twice with the same key: money moves once, the second one is a replay.
        String idempotencyKey = UUID.randomUUID().toString();
        assertThat(deposit(authorization, accountId, idempotencyKey).getStatusCode().value()).isEqualTo(201);
        assertThat(deposit(authorization, accountId, idempotencyKey).getStatusCode().value()).isEqualTo(201);

        assertThat(transferCount("created")).isEqualTo(createdBefore + 1);
        assertThat(transferCount("replayed")).isEqualTo(replayedBefore + 1);

        String metrics = restClient.get()
                .uri("http://localhost:" + managementPort + "/actuator/prometheus")
                .retrieve().body(String.class);
        assertThat(metrics).contains("wallet_transfers_total{outcome=\"replayed\",type=\"DEPOSIT\"}");
    }

    // These requests have no token, so they get 401. That is on purpose: RequestIdFilter runs
    // before Spring Security, so even a rejected request has an id (and a log line).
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

    // A server error must stay a server error, also for a caller without a token.
    // PostgreSQL refuses text that contains a NUL character (code 0), so this login fails inside the database.
    // Spring then forwards the request to /error. If /error needed a token, the caller would get
    // a misleading 401 that looks like "wrong password". This needs a real server (MockMvc does
    // not forward to /error), which is why the test lives here.
    @Test
    void serverErrorWithoutToken_isNotHiddenBehind401() {
        ResponseEntity<String> response = restClient.post()
                .uri("http://localhost:" + port + "/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"username\": \"ayse\\u0000\", \"password\": \"password123\"}")
                .retrieve().toEntity(String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(500);
    }

    // Registers a new user, logs in and returns "Bearer <token>".
    private String logInNewUser() {
        String username = "metrics_" + UUID.randomUUID().toString().substring(0, 8);
        String credentials = "{\"username\": \"" + username + "\", \"password\": \"password123\"}";
        restClient.post().uri("http://localhost:" + port + "/auth/register")
                .contentType(MediaType.APPLICATION_JSON).body(credentials).retrieve().toBodilessEntity();
        String loginJson = restClient.post().uri("http://localhost:" + port + "/auth/login")
                .contentType(MediaType.APPLICATION_JSON).body(credentials).retrieve().body(String.class);
        return "Bearer " + JsonPath.read(loginJson, "$.accessToken");
    }

    private ResponseEntity<String> getAccountOne(String requestId) {
        RestClient.RequestHeadersSpec<?> request = restClient.get().uri("http://localhost:" + port + "/accounts/1");
        if (requestId != null) {
            request.header(RequestIdFilter.HEADER, requestId);
        }
        return request.retrieve().toEntity(String.class);
    }

    private ResponseEntity<String> deposit(String authorization, Integer accountId, String idempotencyKey) {
        return restClient.post()
                .uri("http://localhost:" + port + "/accounts/" + accountId + "/deposits")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"amount\": 10.00}")
                .retrieve().toEntity(String.class);
    }

    private double transferCount(String outcome) {
        return meterRegistry.counter("wallet.transfers", "type", "DEPOSIT", "outcome", outcome).count();
    }
}
