# Wallet Ledger Service

[![CI](https://github.com/ibaranyildiz/wallet-ledger-service/actions/workflows/ci.yml/badge.svg)](https://github.com/ibaranyildiz/wallet-ledger-service/actions/workflows/ci.yml)

A wallet service with virtual balances (no real money), built with Java 21, Spring Boot and PostgreSQL.
Every money movement is written to a **double-entry ledger**, and an account's balance is always
**calculated from its ledger entries**, never stored. Transfers are safe under concurrency
(row locks, taken in a fixed order) and retries are safe (`Idempotency-Key`).
Users log in with a JWT and can only use their own accounts.
Every money movement is also published to **Kafka** through a **transactional outbox**, so other services
hear about each one without Kafka ever being able to block or lose a payment.

## Quick start

Requirements: Docker. Nothing else needs to be installed.

```bash
docker compose up --build
```

Then open Swagger UI: http://localhost:8080/swagger-ui.html

```bash
# Register and log in. The login answer contains a token (JWT) that is valid for one hour.
curl -X POST localhost:8080/auth/register -H 'Content-Type: application/json' \
     -d '{"username": "ayse", "password": "ayse-password"}'
TOKEN=$(curl -s -X POST localhost:8080/auth/login -H 'Content-Type: application/json' \
     -d '{"username": "ayse", "password": "ayse-password"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')

# Open two accounts (they belong to ayse)
curl -X POST localhost:8080/accounts -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"ownerName": "Ayse"}'
curl -X POST localhost:8080/accounts -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"ownerName": "Ayse savings"}'

# Deposit 100.00 into account 2 (account 1 is the EXTERNAL system account)
curl -X POST localhost:8080/accounts/2/deposits -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -H 'Idempotency-Key: 6f1c0d1e-0001' -d '{"amount": 100.00}'

# Send 30.00 from account 2 to account 3
curl -X POST localhost:8080/transfers -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -H 'Idempotency-Key: 6f1c0d1e-0002' \
     -d '{"fromAccountId": 2, "toAccountId": 3, "amount": 30.00}'

# Balance and statement
curl localhost:8080/accounts/2 -H "Authorization: Bearer $TOKEN"
curl 'localhost:8080/accounts/2/history?page=0&size=20' -H "Authorization: Bearer $TOKEN"
```

In Swagger UI, log in with `POST /auth/login`, click **Authorize** and paste the `accessToken`.

Every deposit and transfer becomes an event on the Kafka topic `wallet.transfers`. To watch them:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
     --bootstrap-server localhost:9092 --topic wallet.transfers --from-beginning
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
| POST   | `/auth/register`                | Create a user (username: 3–30 of `a-z 0-9 _`; password: 8 characters to 72 bytes) | 201 |
| POST   | `/auth/login`                   | Get a JWT, valid for one hour                 | 200     |
| POST   | `/accounts`                     | Open an account for the logged-in user        | 201     |
| GET    | `/accounts/{id}`                | Own account with its current balance          | 200     |
| POST   | `/accounts/{id}/deposits`       | Deposit money into an own account (needs `Idempotency-Key`) | 201 |
| POST   | `/transfers`                    | Move money from an own account to any user account (needs `Idempotency-Key`) | 201 |
| GET    | `/accounts/{id}/history`        | Own account's ledger entries, newest first (`page`, `size` ≤ 100) | 200 |

Everything except `/auth/*` and Swagger needs the header `Authorization: Bearer <token>`.

Every response carries an `X-Request-Id` header. A caller may send its own (letters, digits and `-`,
at most 64 characters); otherwise the service creates one. All log lines of a request carry this id.

Errors use the standard [Problem Details](https://www.rfc-editor.org/rfc/rfc9457) JSON format:

| Status | When |
|--------|------|
| 400 | Invalid request: bad amount (≤ 0 or more than 2 decimals), missing `Idempotency-Key`, transfer to the same account, EXTERNAL account in a transfer, invalid username or password format |
| 401 | Missing, changed or expired token; wrong username or password at login |
| 403 | The account belongs to another user |
| 404 | Account not found |
| 409 | Username already taken; or another request with the same `Idempotency-Key` was processed at the same moment (safe to retry) |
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

## Events (transactional outbox)

After every deposit and transfer, other services (for example a notification service) need to know.
Sending to Kafka inside the transfer would be wrong either way: if Kafka is down, the payment fails;
if the application crashes between the database commit and the send, the event is lost forever.

So the transfer only writes to its own database:

1. `LedgerService` saves the transfer, its two ledger entries **and an `outbox_events` row** in one
   transaction. They are committed together or rolled back together.
2. `OutboxPublisher` runs every 500 ms. It takes up to 500 unsent events, oldest first, with
   `SELECT ... FOR UPDATE SKIP LOCKED`, hands them all to the Kafka client, waits for Kafka's confirmation
   (`acks=all`) and only then sets `published_at`. If Kafka does not answer, the events stay unsent and
   the next run tries again.
3. `SKIP LOCKED` lets several copies of the application publish at the same time without taking the
   same event and without waiting for each other.

The result is **at-least-once** delivery: an event is never lost, but it can arrive twice (for example
when the application stops after Kafka confirmed and before `published_at` was saved). Every event
carries a unique `eventId`, so a consumer can skip repeats.

Message on topic `wallet.transfers` (3 partitions, key = transfer id):

```json
{"eventId": "b323ba04-...", "transferId": 28299, "type": "TRANSFER",
 "fromAccountId": 54, "toAccountId": 55, "amount": 30.00, "createdAt": "2026-12-01T03:43:56.161932Z"}
```

Tests (real Kafka in Testcontainers) cover: one event per movement and none for a rejected or repeated
request; the transfer rolling back when its event cannot be saved; delivery to Kafka; transfers working
while Kafka is frozen (`docker pause`) and the event arriving afterwards, both when Kafka stops while the
application runs and when the application starts without Kafka; and two publishers never taking the same event.

## Security

- **Passwords** are stored only as BCrypt hashes (salted and slow on purpose). Passwords longer than
  72 bytes are rejected, because BCrypt ignores everything after the 72nd byte.
- **Login** returns a JWT signed with HS256. It holds the user id (`sub`) and expires after one hour.
  The server keeps no sessions: Spring Security (OAuth2 resource server) checks the signature and the
  expiry on every request. The signing key comes from `WALLET_JWT_SECRET`; the application refuses to
  start without one (or with one shorter than 32 bytes).
- **Ownership:** every user account belongs to one user. Only the owner can see it, deposit into it,
  read its history or send money from it (otherwise `403`); anyone can send money *to* it.
  The database enforces that a `USER` account has an owner and the `EXTERNAL` account has none.
- Wrong password and unknown username give the same `401` answer.
- Tests cover a missing token, a token with a changed user id, an expired token, a token signed with
  another key, and every ownership rule.
- Docker Compose publishes its ports on `127.0.0.1` only, because it uses demo secrets that are public in
  this repository (database password, JWT key). A real deployment reads its own secrets from a secret store.
- Not built on purpose: refresh tokens, logout (a JWT stays valid until it expires) and rate limiting of
  login attempts, which belongs in front of the service (reverse proxy or API gateway).

## Observability

- **Metrics:** Spring Boot Actuator + Micrometer, in Prometheus format at `:8081/actuator/prometheus`.
  Actuator runs on its own port, 8081, which Docker Compose does not publish: only Prometheus
  (inside the Compose network) can read it, and only `health` and `prometheus` are exposed.
- **Business metric:** `wallet_transfers_total{type, outcome}`. `outcome="created"` means money moved,
  `outcome="replayed"` means a repeated request with the same `Idempotency-Key` (also a `201`, so the
  HTTP metrics alone cannot tell them apart).
- **Outbox metric:** `wallet_outbox_pending`, the number of events not sent to Kafka yet. Close to 0
  normally; growing means Kafka is down or the publisher cannot keep up.
- **Dashboard** (`monitoring/grafana/dashboards/wallet-ledger.json`): requests per second, p95 response
  time, money movements, error responses, database connection pool, JVM heap, CPU, outbox events waiting.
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
and k6, the application, PostgreSQL and Kafka all shared that VM, so these numbers are for comparison, not capacity.

Each version was started as a fresh stack (empty database) and the test was run twice: the first run
meets a freshly started JVM that is still compiling the hot code paths, the second meets a warmed-up one.
One measurement each, so differences of a few percent are noise.

| Version | Run | spread | p95 | hot account | p95 | Failed |
|---------|-----|--------|-----|-------------|-----|--------|
| before the outbox | 1st (cold) | 474 / s | 86 ms | 404 / s | 96 ms | 0 |
| before the outbox | 2nd (warm) | 1,172 / s | 31 ms | 494 / s | 56 ms | 0 |
| with outbox + Kafka | 1st (cold) | 312 / s | 147 ms | 293 / s | 145 ms | 0 |
| with outbox + Kafka | 2nd (warm) | 677 / s | 68 ms | 400 / s | 93 ms | 0 |

The outbox costs throughput here: every transfer writes one more row, the publisher reads and updates
those rows, and the Kafka broker runs on the same 2 CPUs. During the warm spread run, up to about 3,900
events waited in the outbox (a few seconds of traffic); they were all sent within about 5 seconds after
the run ended. During the hot-account run fewer than 200 were waiting at any time.
(Earlier versions of this README showed ~485 / s for spread; those were first runs on a cold JVM.)

After the runs: the whole ledger summed to `0.00`, every transfer's entries summed to zero, every one of
the 150,592 transfers made since the outbox was added had exactly one outbox event, all of them were sent,
and the Kafka topic held exactly 150,592 messages. During the runs the VM's CPU was close to 100%.

**What the numbers showed: the cost of calculating the balance.** The balance is not stored; a transfer
sums the sender's ledger entries while it holds the lock. That sum grows with the account's history.
In a 120-second hot-account run (measured before login was added), throughput fell as the hot account
collected entries:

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
- **Transactional outbox instead of sending to Kafka inside the transfer:** the event is committed with
  the transfer, so Kafka being down never fails a payment and a crash never loses an event. The price is
  at-least-once delivery (consumers must skip repeats by `eventId`) and a short delay (up to ~0.5 s normally).
  Polling the table was chosen over change data capture (Debezium): no extra infrastructure to run.
- **Database as the last line of defence:** `CHECK` constraints, foreign keys, a unique key and an
  append-only trigger hold even if the Java code has a bug.
- **Tests against real PostgreSQL** (Testcontainers), never H2, because locking behaviour is database specific.

## Development

Requirements: Java 21 and Docker. No local PostgreSQL or Kafka is needed:
the tests and the local run start them in containers (Testcontainers).

```bash
./mvnw verify                 # run all tests (101, including concurrency and Kafka tests) and check coverage
./mvnw spring-boot:test-run   # run the app locally with PostgreSQL and Kafka containers
```

**Colima users:** Testcontainers cannot find Colima's Docker socket by default. Add this to `~/.zshrc`:

```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

The tests start PostgreSQL and Kafka containers. In a small Docker VM (2 GB), stop the Compose stack
first (`docker compose stop`), or the containers may not fit in memory.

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
  user/      User entity, register and login (AuthController, AuthService)
  outbox/    OutboxEvent entity, OutboxPublisher (sends waiting events to Kafka), Kafka topic
  SecurityConfig.java           which requests need a token, JWT signing key, BCrypt
  GlobalExceptionHandler.java   exceptions -> HTTP status codes
  RequestIdFilter.java          request id for logs, one log line per request
src/main/resources/db/migration/   Flyway migrations V1..V6 (the only way the schema changes)
src/test/java/com/walletledger/    API, concurrency and outbox tests on real PostgreSQL and Kafka
monitoring/                        Prometheus configuration, Grafana data source and dashboard
load-test/                         k6 load test
```

## Tech stack

Java 21 · Spring Boot 4 · Spring Data JPA · Spring Security (JWT, BCrypt) · PostgreSQL 18 · Flyway · Apache Kafka 4 (KRaft) · springdoc-openapi ·
Spring Boot Actuator · Micrometer · Prometheus · Grafana · k6 · JUnit 5 · Testcontainers · JaCoCo ·
Docker · GitHub Actions · Trivy · Dependabot
