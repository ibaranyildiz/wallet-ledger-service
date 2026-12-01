package com.walletledger.user;

import jakarta.validation.constraints.NotBlank;

// The JSON body of POST /auth/login.
public record LoginRequest(
        @NotBlank String username,
        @NotBlank String password) {
}
