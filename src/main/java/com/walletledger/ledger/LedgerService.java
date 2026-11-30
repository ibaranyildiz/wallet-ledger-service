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
    // @Transactional: the three inserts below succeed together or fail together.
    // If the second entry fails, the first one is rolled back, so the ledger never
    // contains half a transfer.
    @Transactional
    public Transfer deposit(Long accountId, BigDecimal requestedAmount) {
        // 100.5 becomes 100.50, the same form the database stores.
        // The request is already validated to have at most 2 decimals, so nothing is rounded here.
        BigDecimal amount = requestedAmount.setScale(2);

        Account account = accountService.getAccount(accountId);
        if (account.getType() != AccountType.USER) {
            throw new InvalidTransferException("Deposits are only allowed into USER accounts");
        }
        Account external = accountService.getExternalAccount();

        Transfer transfer = transferRepository.save(
                new Transfer(TransferType.DEPOSIT, external.getId(), account.getId(), amount));

        // Money leaves the outside world (negative) and arrives in the user's account (positive).
        ledgerEntryRepository.save(new LedgerEntry(transfer.getId(), external.getId(), amount.negate()));
        ledgerEntryRepository.save(new LedgerEntry(transfer.getId(), account.getId(), amount));

        return transfer;
    }

    // The balance is never stored. It is always the sum of the account's ledger entries.
    public BigDecimal getBalance(Long accountId) {
        return ledgerEntryRepository.sumAmountByAccountId(accountId);
    }
}
