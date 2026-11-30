package com.walletledger.ledger;

import com.walletledger.account.Account;
import com.walletledger.account.AccountService;
import com.walletledger.account.AccountType;
import java.math.BigDecimal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// All money movements go through this class.
// Every movement writes one transfer row and two ledger entries (-amount and +amount),
// so the entries of a transfer always add up to zero.
@Service
public class LedgerService {

    private final AccountService accountService;
    private final TransferRepository transferRepository;
    private final LedgerEntryRepository ledgerEntryRepository;

    public LedgerService(AccountService accountService,
                         TransferRepository transferRepository,
                         LedgerEntryRepository ledgerEntryRepository) {
        this.accountService = accountService;
        this.transferRepository = transferRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    // A deposit is a transfer from the EXTERNAL account to a user account.
    // @Transactional: all the inserts succeed together or fail together,
    // so the ledger never contains half a transfer.
    // No lock is needed here: a deposit only adds money to the user account,
    // and the EXTERNAL account is allowed to go below zero.
    @Transactional
    public Transfer deposit(Long accountId, BigDecimal amount) {
        Account account = accountService.getAccount(accountId);
        if (account.getType() != AccountType.USER) {
            throw new InvalidTransferException("Deposits are only allowed into USER accounts");
        }
        Account external = accountService.getExternalAccount();

        return recordTransfer(TransferType.DEPOSIT, external.getId(), account.getId(), amount);
    }

    // Moves money from one user account to another.
    //
    // The danger: two transfers at the same time could both read the same balance,
    // both pass the check, and both write. The sender would go below zero.
    // The fix: lock the accounts FIRST, then read the balance. A second transfer
    // from the same account waits at the lock until the first one has committed,
    // so it reads the new balance.
    @Transactional
    public Transfer transfer(Long fromAccountId, Long toAccountId, BigDecimal amount) {
        if (fromAccountId.equals(toAccountId)) {
            throw new InvalidTransferException("Cannot transfer to the same account");
        }

        // Always lock the account with the smaller id first.
        // If A->B locked A then B, and B->A locked B then A, each one could hold one lock
        // and wait forever for the other (a deadlock). With one fixed order that cannot happen.
        Account first = accountService.getAccountForUpdate(Math.min(fromAccountId, toAccountId));
        Account second = accountService.getAccountForUpdate(Math.max(fromAccountId, toAccountId));
        if (first.getType() != AccountType.USER || second.getType() != AccountType.USER) {
            throw new InvalidTransferException("Transfers are only allowed between USER accounts");
        }

        // Invariant 3: a user account never goes below zero.
        // We hold the lock, so nobody else can spend from this account between this check and our write.
        BigDecimal balance = getBalance(fromAccountId);
        if (balance.compareTo(amount) < 0) {
            throw new InsufficientFundsException(fromAccountId);
        }

        return recordTransfer(TransferType.TRANSFER, fromAccountId, toAccountId, amount);
    }

    // The balance is never stored. It is always the sum of the account's ledger entries.
    public BigDecimal getBalance(Long accountId) {
        return ledgerEntryRepository.sumAmountByAccountId(accountId);
    }

    // Writes one transfer row and its two ledger entries. Used by deposit() and transfer(),
    // so the "entries add up to zero" rule lives in exactly one place.
    private Transfer recordTransfer(TransferType type, Long fromAccountId, Long toAccountId,
                                    BigDecimal requestedAmount) {
        // 100.5 becomes 100.50, the same form the database stores.
        // The request is already validated to have at most 2 decimals, so nothing is rounded here.
        BigDecimal amount = requestedAmount.setScale(2);

        Transfer transfer = transferRepository.save(new Transfer(type, fromAccountId, toAccountId, amount));

        // Money leaves the sender (negative) and arrives at the receiver (positive).
        ledgerEntryRepository.save(new LedgerEntry(transfer.getId(), fromAccountId, amount.negate()));
        ledgerEntryRepository.save(new LedgerEntry(transfer.getId(), toAccountId, amount));

        return transfer;
    }
}
