package com.walletledger.user;

// What POST /auth/login sends back. The client sends accessToken in every later request:
//   Authorization: Bearer <accessToken>
// expiresInSeconds tells the client when it has to log in again.
public record TokenResponse(String accessToken, String tokenType, long expiresInSeconds) {
}
