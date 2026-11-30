package com.walletledger.account;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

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

    // The database fills this column with now(), so we only read it.
    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private OffsetDateTime createdAt;

    // JPA needs an empty constructor to create objects when it reads rows.
    protected Account() {
    }

    public Account(String ownerName, AccountType type) {
        this.ownerName = ownerName;
        this.type = type;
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

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
