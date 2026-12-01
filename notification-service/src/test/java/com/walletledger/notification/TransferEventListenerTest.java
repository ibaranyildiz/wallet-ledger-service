package com.walletledger.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;

// The whole service with a real Kafka and a real PostgreSQL. The tests put messages on the topic,
// exactly as the wallet service does, and wait until the listener has handled them.
//
// To know that a message was handled (even one that creates no notification), a test sends a last,
// normal "marker" event with the SAME key. Messages with the same key go to the same partition and
// are read in order: once the marker's notification exists, every message before it was handled.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class TransferEventListenerTest {

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Test
    void transferEvent_createsANotificationForTheReceiver() {
        long transferId = newTransferId();

        send(transferId, transferEvent(UUID.randomUUID(), transferId, "TRANSFER", 54, 55, "30.00"));

        Notification notification = awaitNotification(transferId);
        assertThat(notification.getAccountId()).isEqualTo(55L);
        assertThat(notification.getMessage()).isEqualTo("You received 30.00 from account 54.");
        assertThat(notification.getAmount()).isEqualByComparingTo("30.00");
        assertThat(notification.getId()).isNotNull();
        assertThat(notification.getCreatedAt()).isNotNull();
    }

    @Test
    void depositEvent_hasItsOwnText() {
        long transferId = newTransferId();

        send(transferId, transferEvent(UUID.randomUUID(), transferId, "DEPOSIT", 1, 54, "100.00"));

        assertThat(awaitNotification(transferId).getMessage()).isEqualTo("You received a deposit of 100.00.");
    }

    // Kafka delivers "at least once": the same event can arrive twice. It must create one notification.
    @Test
    void sameEventTwice_createsOneNotification() {
        long transferId = newTransferId();
        UUID eventId = UUID.randomUUID();
        String event = transferEvent(eventId, transferId, "TRANSFER", 54, 55, "30.00");
        long markerId = newTransferId();

        send(transferId, event);
        send(transferId, event);
        sendMarker(transferId, markerId);

        awaitNotification(markerId);
        assertThat(notificationsFor(transferId)).hasSize(1);
        // The service remembered the event's id; that is how it recognised the repeat.
        ProcessedEvent processed = processedEventRepository.findById(eventId).orElseThrow();
        assertThat(processed.getEventId()).isEqualTo(eventId);
        assertThat(processed.getProcessedAt()).isNotNull();
    }

    // A message that cannot be read must be skipped. It must not block the messages behind it.
    @Test
    void invalidMessages_areSkipped_andTheNextEventIsStillHandled() {
        long transferId = newTransferId();
        long markerId = newTransferId();

        send(transferId, "this is not JSON");
        // Valid JSON, but without an eventId: the service could not recognise a repeat of it.
        send(transferId, "{\"transferId\": " + transferId + ", \"toAccountId\": 55, \"amount\": 5.00}");
        sendMarker(transferId, markerId);

        awaitNotification(markerId);
        assertThat(notificationsFor(transferId)).isEmpty();
    }

    // Every test uses its own transfer ids, so the tests do not see each other's notifications.
    private long newTransferId() {
        return Math.abs(UUID.randomUUID().getMostSignificantBits() % 1_000_000_000L);
    }

    // The message in the same format as the wallet service's TransferCompletedEvent.
    private String transferEvent(UUID eventId, long transferId, String type, long from, long to, String amount) {
        return "{\"eventId\": \"" + eventId + "\", \"transferId\": " + transferId + ", \"type\": \"" + type
                + "\", \"fromAccountId\": " + from + ", \"toAccountId\": " + to + ", \"amount\": " + amount
                + ", \"createdAt\": \"2026-12-01T10:00:00Z\"}";
    }

    // key: the partition is chosen by the key, like in the wallet service.
    private void send(long key, String message) {
        kafkaTemplate.send(TransferEventListener.TRANSFERS_TOPIC, String.valueOf(key), message).join();
    }

    private void sendMarker(long key, long markerTransferId) {
        send(key, transferEvent(UUID.randomUUID(), markerTransferId, "TRANSFER", 54, 55, "1.00"));
    }

    private Notification awaitNotification(long transferId) {
        await().atMost(Duration.ofSeconds(30)).until(() -> !notificationsFor(transferId).isEmpty());
        return notificationsFor(transferId).get(0);
    }

    private List<Notification> notificationsFor(long transferId) {
        return notificationRepository.findAll().stream()
                .filter(notification -> notification.getTransferId() == transferId)
                .toList();
    }
}
