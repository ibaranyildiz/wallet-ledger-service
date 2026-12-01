package com.walletledger.account;

import org.springframework.stereotype.Service;

// The service holds the business logic. The controller talks HTTP,
// the repository talks to the database, and this class sits between them.
@Service
public class AccountService {

    private final AccountRepository accountRepository;

    // Spring sees the constructor parameter and passes the repository in (dependency injection).
    public AccountService(AccountRepository accountRepository) {
        this.accountRepository = accountRepository;
    }

    // The API can only create USER accounts. The EXTERNAL account is created by Flyway.
    // The new account belongs to the user who is logged in.
    public Account createAccount(String ownerName, Long userId) {
        Account account = new Account(ownerName, AccountType.USER, userId);
        return accountRepository.save(account);
    }

    // Only the owner may see an account or move money out of it. Anyone else gets 403.
    // Used by AccountController.getAccount() and by LedgerService (deposit, transfer, history).
    public void checkOwner(Account account, Long userId) {
        if (!userId.equals(account.getUserId())) {
            throw new AccountAccessDeniedException(account.getId());
        }
    }

    public Account getAccount(Long accountId) {
        return accountRepository.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
    }

    // Same as getAccount(), but also locks the account row until the transaction ends.
    // It only makes sense inside a @Transactional method: the lock is released at commit or rollback.
    public Account getAccountForUpdate(Long accountId) {
        return accountRepository.findByIdForUpdate(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
    }

    // The EXTERNAL account is created by the V1 migration, so it must always exist.
    public Account getExternalAccount() {
        return accountRepository.findByType(AccountType.EXTERNAL)
                .orElseThrow(() -> new IllegalStateException("EXTERNAL account is missing"));
    }
}
