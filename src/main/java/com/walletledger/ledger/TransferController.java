package com.walletledger.ledger;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// HTTP endpoints that move money.
@RestController
public class TransferController {

    private final LedgerService ledgerService;

    public TransferController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    // POST /accounts/5/deposits  {"amount": 100.50}  ->  201 Created
    @PostMapping("/accounts/{accountId}/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    public TransferResponse deposit(@PathVariable Long accountId,
                                    @Valid @RequestBody DepositRequest request) {
        Transfer transfer = ledgerService.deposit(accountId, request.amount());
        return TransferResponse.from(transfer);
    }
}
