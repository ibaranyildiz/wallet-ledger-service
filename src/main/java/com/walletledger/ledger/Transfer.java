package com.walletledger.ledger;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.hibernate.annotations.Immutable;

// One money movement: "from" sent "amount" to "to".
// This row describes what happened; the balances come from the ledger entries.
// @Immutable: Hibernate never sends an UPDATE for this entity. There are no setters either.
@Entity
@Immutable
@Table(name = "transfers")
public class Transfer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransferType type;

    // We keep the account ids as plain numbers instead of @ManyToOne relations.
    // Simpler to read, and no hidden extra queries when we load a transfer.
    @Column(name = "from_account_id", nullable = false)
    private Long fromAccountId;

    @Column(name = "to_account_id", nullable = false)
    private Long toAccountId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    // The key the client sent in the Idempotency-Key header. Unique in the database.
    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private String idempotencyKey;

    protected Transfer() {
    }

    public Transfer(TransferType type, Long fromAccountId, Long toAccountId, BigDecimal amount,
                    String idempotencyKey) {
        this.type = type;
        this.fromAccountId = fromAccountId;
        this.toAccountId = toAccountId;
        this.amount = amount;
        // PostgreSQL stores time in microseconds (6 digits after the second). On Linux, Java's clock
        // has nanoseconds (9 digits). Without truncating, the response right after save() would show
        // a different time than the same transfer read back from the database later.
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        this.idempotencyKey = idempotencyKey;
    }

    public Long getId() {
        return id;
    }

    public TransferType getType() {
        return type;
    }

    public Long getFromAccountId() {
        return fromAccountId;
    }

    public Long getToAccountId() {
        return toAccountId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }
}
