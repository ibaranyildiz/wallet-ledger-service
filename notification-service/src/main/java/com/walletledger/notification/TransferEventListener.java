package com.walletledger.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

// Reads every money movement from Kafka and creates a notification for the receiving account.
//
// Kafka delivers "at least once": after a crash or a rebalance, an event can arrive again.
// This listener is an idempotent consumer: it remembers the eventId of every handled event
// (processed_events) and skips the ones it has seen, so a repeat never creates a second notification.
@Component
public class TransferEventListener {

    public static final String TRANSFERS_TOPIC = "wallet.transfers";

    private static final Logger log = LoggerFactory.getLogger(TransferEventListener.class);

    private final NotificationRepository notificationRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final JsonMapper jsonMapper;

    public TransferEventListener(NotificationRepository notificationRepository,
                                 ProcessedEventRepository processedEventRepository,
                                 JsonMapper jsonMapper) {
        this.notificationRepository = notificationRepository;
        this.processedEventRepository = processedEventRepository;
        this.jsonMapper = jsonMapper;
    }

    // Spring calls this method for every message on the topic.
    //
    // groupId: all copies of this service form one consumer group. Kafka gives each partition to
    // exactly one member of the group, so every event is handled by one copy, not by all of them.
    // Kafka remembers how far the group has read (its offset), so after a restart it continues there.
    //
    // @Transactional: "remember the event id" and "save the notification" succeed or fail together.
    // Only after this method returns does Spring tell Kafka that the message is done (commits the offset).
    // If the service crashes in between, Kafka delivers the message again, and processed_events
    // recognises it.
    @KafkaListener(topics = TRANSFERS_TOPIC, groupId = "notification-service")
    @Transactional
    public void onTransferCompleted(String message) {
        // A message that is not valid JSON throws here. KafkaErrorHandlingConfig skips such messages.
        TransferCompletedEvent event = jsonMapper.readValue(message, TransferCompletedEvent.class);
        if (event.eventId() == null || event.toAccountId() == null || event.amount() == null) {
            throw new IllegalArgumentException("Event without eventId, toAccountId or amount: " + message);
        }

        if (processedEventRepository.insertIfAbsent(event.eventId()) == 0) {
            log.info("Event {} was already handled, skipping it", event.eventId());
            return;
        }

        String text;
        if ("DEPOSIT".equals(event.type())) {
            text = "You received a deposit of " + event.amount().toPlainString() + ".";
        } else {
            text = "You received " + event.amount().toPlainString() + " from account " + event.fromAccountId() + ".";
        }
        notificationRepository.save(new Notification(event.toAccountId(), event.transferId(), event.amount(), text));
        log.info("Notification for account {}: {}", event.toAccountId(), text);
    }
}
