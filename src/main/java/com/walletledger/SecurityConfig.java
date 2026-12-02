package com.walletledger;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import java.nio.charset.StandardCharsets;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.web.SecurityFilterChain;

// Who may call what.
//
// Every request except register, login, Swagger and the Actuator endpoints must carry a valid
// token: "Authorization: Bearer <token>". Spring Security checks the token's signature and
// expiry time before our controller runs. No token, a changed token or an expired token: 401.
//
// "Is this account yours?" is not checked here but in the services (AccountService.checkOwner),
// because only they know who owns an account. Someone else's account: 403.
//
// The two annotations at the top add the "Authorize" button to Swagger UI.
@Configuration
@SecurityScheme(name = "bearerToken", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@OpenAPIDefinition(security = @SecurityRequirement(name = "bearerToken"))
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.POST, "/auth/register", "/auth/login").permitAll()
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        // These live on the private port 8081 (see application.properties):
                        // Prometheus, the Docker health check and the Kubernetes probes
                        // (/actuator/health/liveness and /actuator/health/readiness) call them without a token.
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/prometheus").permitAll()
                        // Spring forwards unhandled errors to /error to write the error answer.
                        // Without this line, a server error (500) on a public endpoint like /auth/login
                        // would come back as 401, as if the password had been wrong.
                        .requestMatchers("/error").permitAll()
                        .anyRequest().authenticated())
                // Read the user from the JWT in the Authorization header.
                .oauth2ResourceServer(resourceServer -> resourceServer.jwt(jwt -> { }))
                // No server-side session: every request proves who it is with its own token.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // CSRF protection is for browsers that send cookies automatically. We use no cookies:
                // the token must be added to each request by the client, so CSRF cannot happen.
                .csrf(csrf -> csrf.disable());
        return http.build();
    }

    // BCrypt: a slow, salted hash made for passwords (see AuthService.register).
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // The same secret key signs the tokens at login (encoder) and checks them on every request (decoder).
    // It comes from the setting wallet.jwt.secret. There is no default in application.properties on purpose:
    // without a secret the application does not start, so it cannot silently fall back to a built-in key.
    // (docker-compose.yml sets a demo key that is public in this repository. That is only acceptable
    // because Compose publishes the API on this computer only; a real deployment needs its own secret.)
    @Bean
    public SecretKey jwtSecretKey(@Value("${wallet.jwt.secret}") String secret) {
        byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        // HS256 needs a key of at least 256 bits (32 bytes); a shorter key would be easier to guess.
        if (secretBytes.length < 32) {
            throw new IllegalStateException("wallet.jwt.secret must be at least 32 bytes long");
        }
        return new SecretKeySpec(secretBytes, "HmacSHA256");
    }

    @Bean
    public JwtEncoder jwtEncoder(SecretKey jwtSecretKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSecretKey));
    }

    @Bean
    public JwtDecoder jwtDecoder(SecretKey jwtSecretKey) {
        return NimbusJwtDecoder.withSecretKey(jwtSecretKey).macAlgorithm(MacAlgorithm.HS256).build();
    }
}
