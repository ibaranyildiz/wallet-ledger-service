package com.walletledger.account;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

// One row of the "accounts" table.
// @Entity tells JPA (Hibernate) that this class is mapped to a database table.
@Entity
@Table(name = "accounts")
public class Account {

    // The database generates the id (IDENTITY column), so we never set it ourselves.
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_name", nullable = false)
    private String ownerName;

    // Stored as text ("USER" or "EXTERNAL"), not as a number, so the table stays readable.
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccountType type;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // The user who owns this account. Null for the EXTERNAL account, which belongs to nobody.
    @Column(name = "user_id")
    private Long userId;

    // JPA needs an empty constructor to create objects when it reads rows.
    protected Account() {
    }

    public Account(String ownerName, AccountType type, Long userId) {
        this.ownerName = ownerName;
        this.type = type;
        this.userId = userId;
        // Set in Java (not only by the database default) so the value is
        // already there in the response right after save().
        // Truncated to microseconds, the precision PostgreSQL stores (see Transfer).
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public Long getId() {
        return id;
    }

    public String getOwnerName() {
        return ownerName;
    }

    public AccountType getType() {
        return type;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Long getUserId() {
        return userId;
    }
}
