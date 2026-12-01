package com.walletledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.walletledger.ApiTestBase;
import com.walletledger.ledger.LedgerService;
import com.walletledger.ledger.Transfer;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

// The transactional outbox (step 11): every money movement writes an event in the same
// transaction, and OutboxPublisher sends the waiting events to a real Kafka.
//
// In these tests the publisher does not run by itself (see ApiTestBase).
// A test calls publishPendingEvents() when it wants the events to be sent.
class OutboxTest extends ApiTestBase {

    @Autowired
    private OutboxPublisher outboxPublisher;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private KafkaContainer kafka;

    @Autowired
    private ProducerFactory<String, String> producerFactory;

    @Test
    void transfer_writesOneEventWithTheTransferDetails() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");

        Long transferId = transferIdOf(transfer(ayse, mehmet, "30.00"));

        // ->> reads one field of the JSONB payload as text.
        Map<String, Object> event = jdbcTemplate.queryForMap("""
                SELECT payload->>'eventId' AS event_id, payload->>'type' AS type,
                       payload->>'fromAccountId' AS from_account, payload->>'toAccountId' AS to_account,
                       payload->>'amount' AS amount, payload->>'createdAt' AS created_at, published_at
                FROM outbox_events WHERE transfer_id = ?
                """, transferId);
        assertThat(UUID.fromString((String) event.get("event_id"))).isNotNull();
        assertThat(event.get("type")).isEqualTo("TRANSFER");
        assertThat(event.get("from_account")).isEqualTo(ayse.toString());
        assertThat(event.get("to_account")).isEqualTo(mehmet.toString());
        assertThat(event.get("amount")).isEqualTo("30.00");
        assertThat(event.get("created_at")).isNotNull();
        // Saved, but not sent yet: nobody has run the publisher.
        assertThat(event.get("published_at")).isNull();
    }

    @Test
    void deposit_writesAnEventToo() throws Exception {
        Long ayse = createAccount("Ayse");

        Long transferId = transferIdOf(deposit(ayse, "100.00"));

        String type = jdbcTemplate.queryForObject(
                "SELECT payload->>'type' FROM outbox_events WHERE transfer_id = ?", String.class, transferId);
        String from = jdbcTemplate.queryForObject(
                "SELECT payload->>'fromAccountId' FROM outbox_events WHERE transfer_id = ?", String.class, transferId);
        assertThat(type).isEqualTo("DEPOSIT");
        assertThat(from).isEqualTo(externalAccountId().toString());
    }

    @Test
    void repeatedRequest_writesNoSecondEvent() throws Exception {
        Long ayse = createAccount("Ayse");
        String key = UUID.randomUUID().toString();

        Transfer first = ledgerService.deposit(userId, ayse, new BigDecimal("50.00"), key);
        Transfer second = ledgerService.deposit(userId, ayse, new BigDecimal("50.00"), key);

        assertThat(second.getId()).isEqualTo(first.getId());
        Integer events = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE transfer_id = ?", Integer.class, first.getId());
        assertThat(events).isEqualTo(1);
    }

    // The heart of the outbox: the transfer and its event succeed or fail TOGETHER.
    // To prove it, we make the database refuse the event (a trigger that only rejects the amount 13.13)
    // and check that the money did not move either.
    @Test
    void ifTheEventCannotBeSaved_theTransferIsRolledBackToo() throws Exception {
        Long ayse = createAccount("Ayse");
        Long mehmet = createAccount("Mehmet");
        deposit(ayse, "100.00");
        String key = UUID.randomUUID().toString();

        jdbcTemplate.execute("""
                CREATE FUNCTION reject_test_event() RETURNS trigger AS $$
                BEGIN
                    RAISE EXCEPTION 'test: this outbox event is refused';
                END;
                $$ LANGUAGE plpgsql
                """);
        jdbcTemplate.execute("""
                CREATE TRIGGER reject_test_event BEFORE INSERT ON outbox_events
                FOR EACH ROW WHEN (NEW.payload->>'amount' = '13.13')
                EXECUTE FUNCTION reject_test_event()
                """);
        try {
            assertThatThrownBy(() -> ledgerService.transfer(userId, ayse, mehmet, new BigDecimal("13.13"), key))
                    .isInstanceOf(DataAccessException.class);
        } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_test_event ON outbox_events");
            jdbcTemplate.execute("DROP FUNCTION reject_test_event()");
        }

        assertThat(balanceOf(ayse)).isEqualByComparingTo("100.00");
        assertThat(balanceOf(mehmet)).isEqualByComparingTo("0.00");
        Integer transfers = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM transfers WHERE idempotency_key = ?", Integer.class, key);
        assertThat(transfers).isZero();
    }

    @Test
    void publisher_sendsTheEventToKafka_andMarksItAsSent() throws Exception {
        Long ayse = createAccount("Ayse");
        Long transferId = transferIdOf(deposit(ayse, "40.00"));
        String eventId = jdbcTemplate.queryForObject(
                "SELECT payload->>'eventId' FROM outbox_events WHERE transfer_id = ?", String.class, transferId);

        publishUntilSent(transferId);

        List<String> messages = messagesInKafkaWithKey(transferId.toString());
        assertThat(messages).isNotEmpty();
        String message = messages.get(0);
        assertThat(JsonPath.<String>read(message, "$.eventId")).isEqualTo(eventId);
        assertThat(JsonPath.<String>read(message, "$.type")).isEqualTo("DEPOSIT");
        assertThat(JsonPath.<Integer>read(message, "$.toAccountId")).isEqualTo(ayse.intValue());
        assertThat(new BigDecimal(JsonPath.read(message, "$.amount").toString())).isEqualByComparingTo("40.00");
    }

    // Why the outbox exists: Kafka being down must not stop payments.
    // "docker pause" freezes the Kafka container, like a server that suddenly stops answering.
    //
    // The publisher can notice that Kafka is down in two places, and both are tried here:
    // 1. Kafka stops while the application is running: the Kafka client knows where Kafka is,
    //    accepts the event, but no confirmation comes back (join() fails after delivery.timeout.ms).
    // 2. The application starts while Kafka is down: the client does not know where Kafka is yet,
    //    and send() itself fails after max.block.ms. Resetting the producer factory throws away
    //    the client and what it knew, like a restart of the application.
    @Test
    void whileKafkaIsDown_transfersStillWork_andTheEventIsSentLater() throws Exception {
        Long ayse = createAccount("Ayse");
        // First, one event that really reaches Kafka, so the Kafka client knows where Kafka is.
        publishUntilSent(transferIdOf(deposit(ayse, "1.00")));
        Long transferId;

        kafka.getDockerClient().pauseContainerCmd(kafka.getContainerId()).exec();
        try {
            transferId = transferIdOf(deposit(ayse, "25.00"));
            assertThat(balanceOf(ayse)).isEqualByComparingTo("26.00");

            // Nothing is marked as sent: neither our event nor any older event that other tests left waiting.
            long waitingBefore = outboxEventRepository.countByPublishedAtIsNull();

            // Case 1: Kafka stopped while the application was running.
            assertThat(outboxPublisher.publishPendingEvents()).isZero();
            assertThat(outboxEventRepository.countByPublishedAtIsNull()).isEqualTo(waitingBefore);

            // Case 2: as if the application had just started while Kafka is down.
            producerFactory.reset();
            assertThat(outboxPublisher.publishPendingEvents()).isZero();
            assertThat(outboxEventRepository.countByPublishedAtIsNull()).isEqualTo(waitingBefore);
            assertThat(publishedAt(transferId)).isNull();
        } finally {
            kafka.getDockerClient().unpauseContainerCmd(kafka.getContainerId()).exec();
        }

        // Kafka is back: the waiting event is sent.
        publishUntilSent(transferId);
        assertThat(messagesInKafkaWithKey(transferId.toString())).isNotEmpty();
    }

    // Two publishers at the same moment (for example two copies of the application) must not
    // take the same event. FOR UPDATE SKIP LOCKED: the second one skips the row the first one locked.
    @Test
    void twoPublishersAtTheSameTime_neverTakeTheSameEvent() throws Exception {
        Long ayse = createAccount("Ayse");
        // At least two events are waiting to be sent.
        deposit(ayse, "1.00");
        deposit(ayse, "2.00");

        List<Long> ids = transactionTemplate.execute(status -> {
            // The first publisher takes the oldest waiting event and keeps it locked
            // until this transaction ends.
            Long firstId = outboxEventRepository.findUnpublishedForUpdate(1).get(0).getId();

            // Meanwhile a second publisher asks for an event, in another thread
            // (so with its own database connection and transaction).
            // Without SKIP LOCKED it would wait for our lock and this would time out after 10 seconds.
            Long secondId = CompletableFuture.supplyAsync(() -> transactionTemplate.execute(
                            otherStatus -> outboxEventRepository.findUnpublishedForUpdate(1).get(0).getId()))
                    .orTimeout(10, TimeUnit.SECONDS)
                    .join();
            return List.of(firstId, secondId);
        });

        assertThat(ids.get(1)).isNotEqualTo(ids.get(0));
    }

    private Long transferIdOf(ResultActions result) throws Exception {
        String json = result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        Integer id = JsonPath.read(json, "$.id");
        return id.longValue();
    }

    private OffsetDateTime publishedAt(Long transferId) {
        return jdbcTemplate.queryForObject(
                "SELECT published_at FROM outbox_events WHERE transfer_id = ?", OffsetDateTime.class, transferId);
    }

    // Runs the publisher until this transfer's event is marked as sent.
    // Other tests leave unsent events behind (the oldest go first), and right after Kafka comes back
    // a run may still fail, so one run is not always enough.
    private void publishUntilSent(Long transferId) {
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            outboxPublisher.publishPendingEvents();
            return publishedAt(transferId) != null;
        });
    }

    // Reads the topic from the first message on and returns every message with this key.
    // A new consumer group each time, so it always starts reading at the beginning.
    private List<String> messagesInKafkaWithKey(String key) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);

        List<String> messages = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(KafkaTopicConfig.TRANSFERS_TOPIC));
            long deadline = System.currentTimeMillis() + 20_000;
            while (messages.isEmpty() && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (key.equals(record.key())) {
                        messages.add(record.value());
                    }
                }
            }
        }
        return messages;
    }
}
