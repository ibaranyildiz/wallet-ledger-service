package com.walletledger.user;

import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// The only endpoints that work without a token (see SecurityConfig).
// @SecurityRequirements() with no value: Swagger UI shows these two without a lock icon.
@RestController
@RequestMapping("/auth")
@SecurityRequirements()
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    // POST /auth/register  {"username": "ayse", "password": "secret-password"}  ->  201 Created
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse register(@Valid @RequestBody RegisterRequest request) {
        User user = authService.register(request.username(), request.password());
        return UserResponse.from(user);
    }

    // POST /auth/login  {"username": "ayse", "password": "secret-password"}  ->  200 OK with a token
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request.username(), request.password());
    }
}
