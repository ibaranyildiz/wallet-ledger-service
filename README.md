# Wallet Ledger Service

[![CI](https://github.com/ibaranyildiz/wallet-ledger-service/actions/workflows/ci.yml/badge.svg)](https://github.com/ibaranyildiz/wallet-ledger-service/actions/workflows/ci.yml)

A wallet service with virtual balances (no real money), built with Java 21, Spring Boot and PostgreSQL.
Every money movement is written to a **double-entry ledger**, and an account's balance is always
**calculated from its ledger entries**, never stored. Transfers are safe under concurrency
(row locks, taken in a fixed order) and retries are safe (`Idempotency-Key`).

## Quick start

Requirements: Docker. Nothing else needs to be installed.

```bash
docker compose up --build
```

Then open Swagger UI: http://localhost:8080/swagger-ui.html

```bash
# Open two accounts
curl -X POST localhost:8080/accounts -H 'Content-Type: application/json' -d '{"ownerName": "Ayse"}'
curl -X POST localhost:8080/accounts -H 'Content-Type: application/json' -d '{"ownerName": "Mehmet"}'

# Deposit 100.00 into account 2 (account 1 is the EXTERNAL system account)
curl -X POST localhost:8080/accounts/2/deposits -H 'Content-Type: application/json' \
     -H 'Idempotency-Key: 6f1c0d1e-0001' -d '{"amount": 100.00}'

# Send 30.00 from account 2 to account 3
curl -X POST localhost:8080/transfers -H 'Content-Type: application/json' \
     -H 'Idempotency-Key: 6f1c0d1e-0002' -d '{"fromAccountId": 2, "toAccountId": 3, "amount": 30.00}'

# Balance and statement
curl localhost:8080/accounts/2
curl 'localhost:8080/accounts/2/history?page=0&size=20'
```

`docker compose down` stops everything and keeps the data; `docker compose down -v` also deletes it.

## API

| Method | Path                            | Description                                   | Success |
|--------|---------------------------------|-----------------------------------------------|---------|
| POST   | `/accounts`                     | Open a user account                           | 201     |
| GET    | `/accounts/{id}`                | Account with its current balance              | 200     |
| POST   | `/accounts/{id}/deposits`       | Deposit money (needs `Idempotency-Key`)       | 201     |
| POST   | `/transfers`                    | Move money between two user accounts (needs `Idempotency-Key`) | 201 |
| GET    | `/accounts/{id}/history`        | Ledger entries, newest first (`page`, `size` ≤ 100) | 200 |

Errors use the standard [Problem Details](https://www.rfc-editor.org/rfc/rfc9457) JSON format:

| Status | When |
|--------|------|
| 400 | Invalid request: bad amount (≤ 0 or more than 2 decimals), missing `Idempotency-Key`, transfer to the same account, EXTERNAL account in a transfer |
| 404 | Account not found |
| 409 | Another request with the same `Idempotency-Key` was processed at the same moment (safe to retry) |
| 422 | Insufficient funds, or the `Idempotency-Key` was already used for a different request |

## Invariants and how they are enforced

| # | Invariant | Enforced by |
|---|-----------|-------------|
| 1 | The ledger entries of a transfer sum to zero | Every movement goes through one method that writes `-amount` and `+amount` in one transaction |
| 2 | Balance = sum of the account's ledger entries | There is no balance column; balance is `SUM(amount)` |
| 3 | A user account never goes below zero | `SELECT ... FOR UPDATE` on both accounts (lower id first, to avoid deadlocks) before the balance check |
| 4 | The same `Idempotency-Key` moves money at most once | Key stored on the transfer, checked before writing; `UNIQUE` constraint as the final guarantee |
| 5 | The ledger is append-only | A database trigger rejects `UPDATE` and `DELETE` on `ledger_entries` |

Deposits come from a special `EXTERNAL` account, the only account that may go below zero,
so a deposit is just another balanced transfer and the whole ledger always sums to zero.

## Design decisions

- **Double-entry ledger, no stored balance.** The balance can never disagree with the history.
- **Pessimistic locking** for transfers: simple to reason about, no retry loops. Locks are always taken
  in account id order, so two opposite transfers cannot deadlock. A test proves both the race
  condition (without locks) and the deadlock (with locks in the wrong order).
- **Client-chosen idempotency keys**, because only the client knows if a request is a retry.
  The key check happens after the locks and before the balance check, so a retried
  "send my whole balance" gets the original result instead of "insufficient funds".
- **Offset pagination** with a fixed `ORDER BY id DESC` and a matching index.
  Keyset pagination would avoid shifting pages on a busy account; offset was chosen for simplicity.
- **Database as the last line of defence:** `CHECK` constraints, foreign keys, a unique key and an
  append-only trigger hold even if the Java code has a bug.
- **Tests against real PostgreSQL** (Testcontainers), never H2, because locking behaviour is database specific.

## Development

Requirements: Java 21 and Docker. No local PostgreSQL is needed:
the tests and the local run start one in a container (Testcontainers).

```bash
./mvnw verify                 # run all tests (63, including concurrency tests)
./mvnw spring-boot:test-run   # run the app locally with a PostgreSQL container
```

**Colima users:** Testcontainers cannot find Colima's Docker socket by default. Add this to `~/.zshrc`:

```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

Colima does not include `docker compose`. Install it with `brew install docker-compose` and add
`"cliPluginsExtraDirs": ["/opt/homebrew/lib/docker/cli-plugins"]` to `~/.docker/config.json`.

CI (GitHub Actions) runs `./mvnw verify` and builds the Docker image on every push to `main` and on every pull request.

## Project structure

```
src/main/java/com/walletledger/
  account/   Account entity, controller (accounts, balance, history), service, repository
  ledger/    LedgerService (deposit, transfer, history), Transfer and LedgerEntry entities
  GlobalExceptionHandler.java   exceptions -> HTTP status codes
src/main/resources/db/migration/   Flyway migrations V1..V4 (the only way the schema changes)
src/test/java/com/walletledger/    API tests and concurrency tests on real PostgreSQL
```

## Tech stack

Java 21 · Spring Boot 4 · Spring Data JPA · PostgreSQL 18 · Flyway · springdoc-openapi ·
JUnit 5 · Testcontainers · Docker · GitHub Actions
