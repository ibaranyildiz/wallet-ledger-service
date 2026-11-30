package com.walletledger.account;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// The JSON body of POST /accounts. A record is a short way to write
// a class that only carries data. The annotations are checked by @Valid in the controller.
public record CreateAccountRequest(
        @NotBlank @Size(max = 100) String ownerName) {
}
