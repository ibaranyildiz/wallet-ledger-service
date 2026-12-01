package com.walletledger.user;

import java.time.Instant;

// What POST /auth/register sends back. The password hash is deliberately not part of it.
public record UserResponse(Long id, String username, Instant createdAt) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getUsername(), user.getCreatedAt());
    }
}
