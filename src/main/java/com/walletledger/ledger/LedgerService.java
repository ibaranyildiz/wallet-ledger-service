package com.walletledger.ledger;

import com.walletledger.account.Account;
import com.walletledger.account.AccountService;
import com.walletledger.account.AccountType;
import com.walletledger.outbox.OutboxEvent;
import com.walletledger.outbox.OutboxEventRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

// All money movements go through this class.
// Every movement writes one transfer row and two ledger entries (-amount and +amount),
// so the entries of a transfer always add up to zero.
//
// Every movement also carries an idempotency key chosen by the client.
// The same key moves money at most once: a repeated request gets the first result back.
//
// Every movement also writes an event for other services into the outbox, in the same transaction.
@Service
public class LedgerService {

    private static final Logger log = LoggerFactory.getLogger(LedgerService.class);

    private final AccountService accountService;
    private final TransferRepository transferRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final JsonMapper jsonMapper;
    private final MeterRegistry meterRegistry;

    public LedgerService(AccountService accountService,
                         TransferRepository transferRepository,
                         LedgerEntryRepository ledgerEntryRepository,
                         OutboxEventRepository outboxEventRepository,
                         JsonMapper jsonMapper,
                         MeterRegistry meterRegistry) {
        this.accountService = accountService;
        this.transferRepository = transferRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.jsonMapper = jsonMapper;
        this.meterRegistry = meterRegistry;
    }

    // A deposit is a transfer from the EXTERNAL account to a user account.
    // @Transactional: all the inserts succeed together or fail together,
    // so the ledger never contains half a transfer.
    // No lock is needed here: a deposit only adds money to the user account,
    // and the EXTERNAL account is allowed to go below zero.
    // userId is the logged-in user: only the owner may deposit into an account.
    @Transactional
    public Transfer deposit(Long userId, Long accountId, BigDecimal amount, String idempotencyKey) {
        Account account = accountService.getAccount(accountId);
        if (account.getType() != AccountType.USER) {
            throw new InvalidTransferException("Deposits are only allowed into USER accounts");
        }
        accountService.checkOwner(account, userId);
        Account external = accountService.getExternalAccount();

        // Invariant 4: was this key used before? Then this is a repeated request.
        Optional<Transfer> previous = transferRepository.findByIdempotencyKey(idempotencyKey);
        if (previous.isPresent()) {
            return replay(previous.get(), TransferType.DEPOSIT, external.getId(), accountId, amount);
        }

        return recordTransfer(TransferType.DEPOSIT, external.getId(), accountId, amount, idempotencyKey);
    }

    // Moves money from one user account to another.
    //
    // The danger: two transfers at the same time could both read the same balance,
    // both pass the check, and both write. The sender would go below zero.
    // The fix: lock the accounts FIRST, then read the balance. A second transfer
    // from the same account waits at the lock until the first one has committed,
    // so it reads the new balance.
    //
    // userId is the logged-in user: they must own the sending account. The receiver can be anyone's.
    @Transactional
    public Transfer transfer(Long userId, Long fromAccountId, Long toAccountId, BigDecimal amount,
                             String idempotencyKey) {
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
        Account sender = first.getId().equals(fromAccountId) ? first : second;
        accountService.checkOwner(sender, userId);

        // Invariant 4: was this key used before? Then this is a repeated request.
        // This check comes AFTER the locks on purpose. If the same request arrives twice at the
        // same moment, the second one waits at the lock until the first has committed,
        // and then it finds the first one's key here.
        // It also comes BEFORE the balance check: a repeated "send all my 100.00" must get
        // the first result back, not "insufficient funds" because the first one already spent it.
        Optional<Transfer> previous = transferRepository.findByIdempotencyKey(idempotencyKey);
        if (previous.isPresent()) {
            return replay(previous.get(), TransferType.TRANSFER, fromAccountId, toAccountId, amount);
        }

        // Invariant 3: a user account never goes below zero.
        // We hold the lock, so nobody else can spend from this account between this check and our write.
        BigDecimal balance = getBalance(fromAccountId);
        if (balance.compareTo(amount) < 0) {
            throw new InsufficientFundsException(fromAccountId);
        }

        return recordTransfer(TransferType.TRANSFER, fromAccountId, toAccountId, amount, idempotencyKey);
    }

    // The balance is never stored. It is always the sum of the account's ledger entries.
    public BigDecimal getBalance(Long accountId) {
        return ledgerEntryRepository.sumAmountByAccountId(accountId);
    }

    // One page of an account's history, newest first. Page numbers start at 0.
    // The account is looked up first, so an unknown account gives 404 instead of an empty page,
    // and someone else's account gives 403.
    @Transactional(readOnly = true)
    public Page<HistoryEntryResponse> getHistory(Long userId, Long accountId, int page, int size) {
        Account account = accountService.getAccount(accountId);
        accountService.checkOwner(account, userId);
        return ledgerEntryRepository.findHistoryByAccountId(accountId, PageRequest.of(page, size));
    }

    // A request came with a key that is already in the database.
    // Same request as the first time: return the first transfer, move no money.
    // Different request with the same key: the client made a mistake, refuse it.
    // Used by deposit() and transfer().
    private Transfer replay(Transfer previous, TransferType type, Long fromAccountId, Long toAccountId,
                            BigDecimal amount) {
        boolean sameRequest = previous.getType() == type
                && previous.getFromAccountId().equals(fromAccountId)
                && previous.getToAccountId().equals(toAccountId)
                // compareTo, not equals: for BigDecimal, 100.5 and 100.50 are not "equal", but they compare as 0.
                && previous.getAmount().compareTo(amount) == 0;
        if (!sameRequest) {
            throw new IdempotencyKeyReusedException(previous.getIdempotencyKey());
        }
        log.info("Repeated request: returning transfer {} again, no money moved", previous.getId());
        countTransfer(type, "replayed");
        return previous;
    }

    // Writes one transfer row, its two ledger entries and its outbox event. Used by deposit() and
    // transfer(), so the "entries add up to zero" rule lives in exactly one place.
    private Transfer recordTransfer(TransferType type, Long fromAccountId, Long toAccountId,
                                    BigDecimal requestedAmount, String idempotencyKey) {
        // 100.5 becomes 100.50, the same form the database stores.
        // The request is already validated to have at most 2 decimals, so nothing is rounded here.
        BigDecimal amount = requestedAmount.setScale(2);

        Transfer transfer;
        try {
            transfer = transferRepository.save(
                    new Transfer(type, fromAccountId, toAccountId, amount, idempotencyKey));
        } catch (DataIntegrityViolationException exception) {
            // Another request with the same key was saved a moment ago, after our check above.
            // The unique constraint stopped us, and the whole transaction is rolled back.
            // (The accounts, the amount and "not the same account" were all checked before,
            // so the unique key is the only rule this insert can break.)
            throw new IdempotencyKeyConflictException(idempotencyKey);
        }

        // Money leaves the sender (negative) and arrives at the receiver (positive).
        ledgerEntryRepository.save(new LedgerEntry(transfer.getId(), fromAccountId, amount.negate()));
        ledgerEntryRepository.save(new LedgerEntry(transfer.getId(), toAccountId, amount));

        // Transactional outbox: the event for other services is saved in the SAME transaction.
        // If anything fails, the transfer, the entries and the event are all rolled back together;
        // if the commit succeeds, all of them are there. We do not send to Kafka here:
        // OutboxPublisher sends the event a moment later, after the commit.
        TransferCompletedEvent event = new TransferCompletedEvent(UUID.randomUUID(), transfer.getId(), type,
                fromAccountId, toAccountId, amount, transfer.getCreatedAt());
        outboxEventRepository.save(new OutboxEvent(transfer.getId(), jsonMapper.writeValueAsString(event)));

        log.info("{} {} created: {} from account {} to account {}",
                type, transfer.getId(), amount, fromAccountId, toAccountId);
        countTransfer(type, "created");
        return transfer;
    }

    // Business metric for Prometheus: wallet_transfers_total{type="TRANSFER", outcome="created"}.
    // The HTTP metrics already count requests, but a repeated request also returns 201,
    // so only this counter tells real money movements ("created") apart from retries ("replayed").
    // Many "replayed" means clients are retrying a lot: maybe our responses are slow or get lost.
    // Used by replay() and recordTransfer().
    private void countTransfer(TransferType type, String outcome) {
        meterRegistry.counter("wallet.transfers", "type", type.name(), "outcome", outcome).increment();
    }
}
