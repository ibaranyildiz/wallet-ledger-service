package com.walletledger.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// Sends the waiting outbox events to Kafka (transactional outbox, step 11).
//
// Every half second it takes the oldest unsent events, sends them to Kafka,
// waits until Kafka confirms each one, and only then marks it as sent (published_at).
//
// What can go wrong, and what happens then:
// - Kafka is down: the send fails, the event stays unsent, and a later run tries again.
//   Transfers keep working, because they only write to the database.
// - The application stops after Kafka confirmed an event but before published_at was saved:
//   after the restart the event is sent again. So an event can arrive twice ("at least once"),
//   but never zero times. A consumer recognises a repeated event by its eventId.
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    // At most this many events per run, so one run never holds its transaction for long.
    private static final int BATCH_SIZE = 500;

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    public OutboxPublisher(OutboxEventRepository outboxEventRepository,
                           KafkaTemplate<String, String> kafkaTemplate,
                           MeterRegistry meterRegistry) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;

        // Metric for Prometheus: wallet_outbox_pending = how many events are waiting to be sent.
        // Normally close to 0. If it keeps growing, Kafka is down or the publisher is too slow.
        Gauge.builder("wallet.outbox.pending", outboxEventRepository, OutboxEventRepository::countByPublishedAtIsNull)
                .description("Outbox events that are not sent to Kafka yet")
                .register(meterRegistry);
    }

    // fixedDelay: the next run starts 500 ms after the previous run has ENDED,
    // so two runs inside one application never overlap. (Several copies of the application
    // may still run at the same time; SKIP LOCKED in the query keeps them apart.)
    //
    // @Transactional: the row locks and the published_at updates belong to one transaction.
    // Returns how many events were sent. The scheduler ignores it; the tests use it.
    @Scheduled(fixedDelay = 500)
    @Transactional
    public int publishPendingEvents() {
        List<OutboxEvent> events = outboxEventRepository.findUnpublishedForUpdate(BATCH_SIZE);

        // 1. Hand every event to the Kafka client without waiting. The client sends them together,
        //    in a few network requests, instead of one request and one wait per event.
        //    (Like dropping all the letters into the mailbox first and checking the receipts later.)
        //    The key decides the partition: messages with the same key land in the same partition, in order.
        List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>();
        for (OutboxEvent event : events) {
            try {
                sends.add(kafkaTemplate.send(KafkaTopicConfig.TRANSFERS_TOPIC,
                        event.getTransferId().toString(), event.getPayload()));
            } catch (RuntimeException exception) {
                // The client does not know where Kafka is (for example the application started while
                // Kafka was down), so it waited max.block.ms and gave up. Every further event would
                // wait just as long, so stop here. Only the events handed over before this one can be
                // marked as sent below.
                log.warn("Could not send outbox event {} to Kafka, will retry: {}",
                        event.getId(), exception.getMessage());
                break;
            }
        }

        // 2. Wait for Kafka's confirmation of each event, in order, and mark the confirmed ones as sent.
        //    At the first failure stop: the rest wait for a later run. (This is where it fails when Kafka
        //    stops while the application is running: the client knew Kafka, but no confirmation comes
        //    back within delivery.timeout.ms.)
        int published = 0;
        for (int i = 0; i < sends.size(); i++) {
            OutboxEvent event = events.get(i);
            try {
                sends.get(i).join();
            } catch (RuntimeException exception) {
                log.warn("Could not send outbox event {} to Kafka, will retry: {}",
                        event.getId(), exception.getMessage());
                break;
            }
            event.markPublished();
            published++;
        }

        if (published > 0) {
            log.debug("Sent {} outbox events to Kafka", published);
        }
        return published;
    }
}
