package com.walletledger.account;

import com.walletledger.ledger.HistoryEntryResponse;
import com.walletledger.ledger.LedgerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.math.BigDecimal;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// The controller is the HTTP door of the application:
// it receives requests, calls the service, and returns JSON.
@RestController
@RequestMapping("/accounts")
public class AccountController {

    private final AccountService accountService;
    private final LedgerService ledgerService;

    public AccountController(AccountService accountService, LedgerService ledgerService) {
        this.accountService = accountService;
        this.ledgerService = ledgerService;
    }

    // POST /accounts  ->  201 Created. A new account has no ledger entries, so its balance is 0.00.
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse createAccount(@Valid @RequestBody CreateAccountRequest request) {
        Account account = accountService.createAccount(request.ownerName());
        return AccountResponse.from(account, new BigDecimal("0.00"));
    }

    // GET /accounts/5  ->  200 OK (or 404 if there is no such account)
    @GetMapping("/{accountId}")
    public AccountResponse getAccount(@PathVariable Long accountId) {
        Account account = accountService.getAccount(accountId);
        BigDecimal balance = ledgerService.getBalance(accountId);
        return AccountResponse.from(account, balance);
    }

    // GET /accounts/5/history?page=0&size=20  ->  200 OK (or 404 if there is no such account)
    // Newest entry first. page starts at 0. size is limited to 100, so one request cannot
    // ask for the whole ledger of a big account. Invalid values give 400.
    // PagedModel is Spring's standard JSON shape for a page: "content" plus a "page" block
    // with size, number, totalElements and totalPages.
    @GetMapping("/{accountId}/history")
    public PagedModel<HistoryEntryResponse> getHistory(
            @PathVariable Long accountId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return new PagedModel<>(ledgerService.getHistory(accountId, page, size));
    }
}
