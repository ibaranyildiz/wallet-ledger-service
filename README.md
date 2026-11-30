# Wallet Ledger Service

> **Work in progress.** This project is being built step by step. The roadmap below shows what is done.

A wallet service with virtual balances, built with Java 21 and Spring Boot.
Every money movement is stored as entries in a double-entry ledger, and an
account's balance is always the sum of its entries.

## Running locally

Requirements: Java 21 and Docker. No local PostgreSQL is needed;
the tests and the local run start one in a Docker container (Testcontainers).

```bash
./mvnw verify              # run all tests
./mvnw spring-boot:test-run   # start the app with a PostgreSQL container
```

Swagger UI: http://localhost:8080/swagger-ui.html

**Colima users:** Testcontainers cannot find Colima's Docker socket by default. Add this to `~/.zshrc`:

```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

## Roadmap

- [x] 1. Project skeleton
- [x] 2. Accounts
- [ ] 3. Ledger and deposit
- [ ] 4. Transfer (without locking)
- [ ] 5. Locking for concurrent transfers
- [ ] 6. Idempotency
- [ ] 7. Transaction history and pagination
- [ ] 8. Docker, CI and full README
