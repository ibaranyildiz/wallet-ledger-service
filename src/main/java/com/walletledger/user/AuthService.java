package com.walletledger.user;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

// Registration and login.
//
// Login gives the client a JWT (JSON Web Token): a small signed text that says
// "this is user 7, valid until 15:00". The client sends it with every request.
// The server does not store logins (no session): it only checks the signature and the expiry
// time of the token. Nobody can change the user id inside the token without breaking the
// signature, because only this server knows the secret key (see SecurityConfig).
@Service
public class AuthService {

    // After one hour the token stops working and the client has to log in again.
    // A stolen token is therefore only useful for a limited time.
    private static final Duration TOKEN_LIFETIME = Duration.ofHours(1);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtEncoder jwtEncoder;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, JwtEncoder jwtEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtEncoder = jwtEncoder;
    }

    public User register(String username, String password) {
        // BCrypt ignores everything after the first 72 bytes, so two long passwords that start
        // the same way would both work. Spring's BCrypt refuses such passwords, so we reject
        // them here with a clear 400 instead of an error later.
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new PasswordTooLongException();
        }
        if (userRepository.existsByUsername(username)) {
            throw new UsernameTakenException(username);
        }

        // BCrypt adds a random "salt" to every password and is slow on purpose (about 0.1 s).
        // Two users with the same password get different hashes, and trying millions of
        // guesses against a stolen hash takes far too long.
        String passwordHash = passwordEncoder.encode(password);
        try {
            return userRepository.save(new User(username, passwordHash));
        } catch (DataIntegrityViolationException exception) {
            // Someone registered the same username a moment ago, after our check above.
            // The UNIQUE constraint stopped the second one.
            throw new UsernameTakenException(username);
        }
    }

    public TokenResponse login(String username, String password) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(InvalidCredentialsException::new);
        // matches() hashes the given password with the salt stored in the hash and compares.
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }

        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                // "sub" (subject) = who the token is about. The controllers read the user id from here.
                .subject(user.getId().toString())
                .claim("username", user.getUsername())
                .issuedAt(now)
                .expiresAt(now.plus(TOKEN_LIFETIME))
                .build();
        // HS256: the token is signed with a secret key (HMAC with SHA-256).
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();

        return new TokenResponse(token, "Bearer", TOKEN_LIFETIME.toSeconds());
    }
}
