package com.walletledger.account;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

// Spring creates the implementation of this interface for us.
// JpaRepository already gives us save(), findById(), findAll() and more.
public interface AccountRepository extends JpaRepository<Account, Long> {

    // Spring builds the query from the method name:
    // SELECT * FROM accounts WHERE type = ?
    Optional<Account> findByType(AccountType type);
}
