package com.walletledger.ledger;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// HTTP endpoints that move money.
//
// Both endpoints require an Idempotency-Key header: a unique value the client picks for each
// money movement (a UUID is a good choice). If the client sends the same request again with
// the same key, for example because the first response was lost, the money moves only once and
// the client gets the first result again. A missing or blank key is rejected with 400.
@RestController
public class TransferController {

    private final LedgerService ledgerService;

    public TransferController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    // POST /accounts/5/deposits  {"amount": 100.50}  ->  201 Created
    // @Size(max = 100) matches the column idempotency_key VARCHAR(100).
    @PostMapping("/accounts/{accountId}/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    public TransferResponse deposit(@PathVariable Long accountId,
                                    @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
                                    @Valid @RequestBody DepositRequest request) {
        Transfer transfer = ledgerService.deposit(accountId, request.amount(), idempotencyKey);
        return TransferResponse.from(transfer);
    }

    // POST /transfers  {"fromAccountId": 2, "toAccountId": 3, "amount": 25.00}  ->  201 Created
    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    public TransferResponse transfer(@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
                                     @Valid @RequestBody TransferRequest request) {
        Transfer transfer = ledgerService.transfer(
                request.fromAccountId(), request.toAccountId(), request.amount(), idempotencyKey);
        return TransferResponse.from(transfer);
    }
}
