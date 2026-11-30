package com.walletledger.account;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// Spring creates the implementation of this interface for us.
// JpaRepository already gives us save(), findById(), findAll() and more.
public interface AccountRepository extends JpaRepository<Account, Long> {

    // Spring builds the query from the method name:
    // SELECT * FROM accounts WHERE type = ?
    Optional<Account> findByType(AccountType type);

    // Reads the account row AND locks it until the current transaction ends.
    // Another transaction that asks for the same row with FOR UPDATE has to wait in line.
    // This is plain SQL (nativeQuery), so the lock is visible right here in the query.
    @Query(value = "SELECT * FROM accounts WHERE id = :accountId FOR UPDATE", nativeQuery = true)
    Optional<Account> findByIdForUpdate(@Param("accountId") Long accountId);
}
