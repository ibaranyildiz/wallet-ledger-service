package com.walletledger.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// One row of the outbox: a message that must be sent to Kafka.
// It is saved together with its transfer (same transaction) and sent later by OutboxPublisher.
// Unlike a ledger entry, this row changes once: publishedAt is filled in after Kafka confirmed it.
@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transfer_id", nullable = false, updatable = false)
    private Long transferId;

    // The JSON text of the message. @JdbcTypeCode(JSON) tells Hibernate that the column is JSONB,
    // so PostgreSQL receives JSON instead of plain text (which a JSONB column would refuse).
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private String payload;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // Null while the event still waits to be sent.
    @Column(name = "published_at")
    private Instant publishedAt;

    protected OutboxEvent() {
    }

    public OutboxEvent(Long transferId, String payload) {
        this.transferId = transferId;
        this.payload = payload;
        // Microseconds, the precision PostgreSQL stores (see Transfer).
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    // Called after Kafka confirmed the message. The UPDATE is sent when the transaction commits.
    public void markPublished() {
        this.publishedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public Long getId() {
        return id;
    }

    public Long getTransferId() {
        return transferId;
    }

    public String getPayload() {
        return payload;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }
}
