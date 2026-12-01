package com.walletledger.user;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// The JSON body of POST /auth/register.
// Usernames are lowercase only, so "Ayse" and "ayse" can never be two different users.
// The password must be at least 8 characters. The upper limit is 72 BYTES (not characters),
// because BCrypt only uses the first 72 bytes; AuthService checks that (a letter like "ş" takes 2 bytes).
public record RegisterRequest(
        @NotNull
        @Pattern(regexp = "[a-z0-9_]{3,30}", message = "must be 3-30 lowercase letters, digits or _")
        String username,

        @NotNull
        @Size(min = 8, max = 72)
        String password) {
}
