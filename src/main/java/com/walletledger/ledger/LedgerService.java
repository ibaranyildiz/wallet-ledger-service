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
    // WARNING (step 4): this version has NO locking, on purpose.
    // It reads the balance, checks it, and then writes. Two requests that run at the
    // same time can both read the same balance, both pass the check, and both write.
    // The account then goes below zero. TransferConcurrencyTest shows this bug.
    // Step 5 fixes it with a lock.
    @Transactional
    public Transfer transfer(Long fromAccountId, Long toAccountId, BigDecimal amount) {
        if (fromAccountId.equals(toAccountId)) {
            throw new InvalidTransferException("Cannot transfer to the same account");
        }

        Account from = accountService.getAccount(fromAccountId);
        Account to = accountService.getAccount(toAccountId);
        if (from.getType() != AccountType.USER || to.getType() != AccountType.USER) {
            throw new InvalidTransferException("Transfers are only allowed between USER accounts");
        }

        // Invariant 3: a user account never goes below zero.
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
