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

With monitoring (Prometheus and a ready-made Grafana dashboard):

```bash
docker compose --profile monitoring up --build
```

Grafana: http://localhost:3000 (the "Wallet Ledger" dashboard opens directly) · Prometheus: http://localhost:9090

## API

| Method | Path                            | Description                                   | Success |
|--------|---------------------------------|-----------------------------------------------|---------|
| POST   | `/accounts`                     | Open a user account                           | 201     |
| GET    | `/accounts/{id}`                | Account with its current balance              | 200     |
| POST   | `/accounts/{id}/deposits`       | Deposit money (needs `Idempotency-Key`)       | 201     |
| POST   | `/transfers`                    | Move money between two user accounts (needs `Idempotency-Key`) | 201 |
| GET    | `/accounts/{id}/history`        | Ledger entries, newest first (`page`, `size` ≤ 100) | 200 |

Every response carries an `X-Request-Id` header. A caller may send its own (letters, digits and `-`,
at most 64 characters); otherwise the service creates one. All log lines of a request carry this id.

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

## Observability

- **Metrics:** Spring Boot Actuator + Micrometer, in Prometheus format at `:8081/actuator/prometheus`.
  Actuator runs on its own port, 8081, which Docker Compose does not publish: only Prometheus
  (inside the Compose network) can read it, and only `health` and `prometheus` are exposed.
- **Business metric:** `wallet_transfers_total{type, outcome}`. `outcome="created"` means money moved,
  `outcome="replayed"` means a repeated request with the same `Idempotency-Key` (also a `201`, so the
  HTTP metrics alone cannot tell them apart).
- **Dashboard** (`monitoring/grafana/dashboards/wallet-ledger.json`): requests per second, p95 response
  time, money movements, error responses, database connection pool, JVM heap, CPU.
- **Logs:** JSON (Elastic Common Schema) in Docker, plain text locally. Every line of a request has its
  `requestId`, and the service writes one line per request (method, path, status, duration).

## Load test

`load-test/transfers.js` ([k6](https://k6.io)) runs two scenarios, 20 virtual users for 30 s each:
**spread** (transfers between random pairs of 50 accounts) and **hot account** (every transfer leaves the
same account, so all of them queue for one row lock). At the end it checks that the 50 accounts still hold
exactly the money deposited and that no account is below zero.

```bash
docker compose up --build -d
docker compose --profile load-test run --rm k6
```

Measured on an Apple M1 laptop (8 GB RAM, macOS 13). Docker ran in a Colima VM with **2 CPUs and 2 GB RAM**,
and k6, the application and PostgreSQL all shared that VM, so these numbers are for comparison, not capacity.

| Scenario | Transfers | Throughput | Average | p95 | Failed |
|----------|-----------|------------|---------|-----|--------|
| spread       | 17,816 in 30 s | ~594 / s | 33 ms | 67 ms | 0 |
| hot account  | 14,073 in 30 s | ~469 / s | 42 ms | 69 ms | 0 |

After the run: the whole ledger summed to `0.00`, every transfer's entries summed to zero, the 50 accounts
still held exactly 50,000,000.00 and no account was below zero. During the run the VM's CPU was close to
100% and all 10 database connections were busy, with up to 10 more requests waiting for one.

**What the numbers showed: the cost of calculating the balance.** The balance is not stored; a transfer
sums the sender's ledger entries while it holds the lock. That sum grows with the account's history.
In a 120-second hot-account run, throughput fell as the hot account collected entries:

| Seconds | 0–20 | 20–40 | 40–60 | 60–80 | 80–100 |
|---------|------|-------|-------|-------|--------|
| Transfers / s | 504 | 390 | 312 | 260 | 228 |

At the end the account had 39,269 entries and its balance query took 7.5 ms (`EXPLAIN ANALYZE`), while a
normal account's took well under 1 ms. A covering index (`INCLUDE (amount)`, so the sum can be read from the
index alone) was tried and measured: no clear improvement (482 → 264 transfers/s in the same test), because
the sum still reads every entry, so it was not kept. The real fix would be balance snapshots (store the balance
up to a given entry and only sum the entries after it). It is not built, because a normal account has few
entries and the snapshot adds a second place where a balance lives. The connection pool was not tuned either:
with the CPU already at its limit, more connections cannot do more work, and in the hot-account case they
would only wait for the same lock.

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
./mvnw verify                 # run all tests (72, including concurrency tests) and check coverage
./mvnw spring-boot:test-run   # run the app locally with a PostgreSQL container
```

**Colima users:** Testcontainers cannot find Colima's Docker socket by default. Add this to `~/.zshrc`:

```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

Colima does not include `docker compose`. Install it with `brew install docker-compose` and add
`"cliPluginsExtraDirs": ["/opt/homebrew/lib/docker/cli-plugins"]` to `~/.docker/config.json`.

CI (GitHub Actions) runs on every push to `main` and on every pull request:

1. `./mvnw verify`: all tests, then a JaCoCo coverage check (the build fails below 90% line coverage;
   the HTML report is kept as a downloadable artifact of the run).
2. Builds the Docker image.
3. Scans the image with [Trivy](https://trivy.dev): the build fails on a HIGH or CRITICAL vulnerability
   that already has a fixed version.

Dependabot opens a pull request every week for outdated Maven libraries, GitHub Actions and Docker images.

## Project structure

```
src/main/java/com/walletledger/
  account/   Account entity, controller (accounts, balance, history), service, repository
  ledger/    LedgerService (deposit, transfer, history), Transfer and LedgerEntry entities
  GlobalExceptionHandler.java   exceptions -> HTTP status codes
  RequestIdFilter.java          request id for logs, one log line per request
src/main/resources/db/migration/   Flyway migrations V1..V4 (the only way the schema changes)
src/test/java/com/walletledger/    API tests and concurrency tests on real PostgreSQL
monitoring/                        Prometheus configuration, Grafana data source and dashboard
load-test/                         k6 load test
```

## Tech stack

Java 21 · Spring Boot 4 · Spring Data JPA · PostgreSQL 18 · Flyway · springdoc-openapi ·
Spring Boot Actuator · Micrometer · Prometheus · Grafana · k6 · JUnit 5 · Testcontainers · JaCoCo ·
Docker · GitHub Actions · Trivy · Dependabot
