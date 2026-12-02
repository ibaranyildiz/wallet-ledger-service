# Wallet Ledger Service

[![CI](https://github.com/ibaranyildiz/wallet-ledger-service/actions/workflows/ci.yml/badge.svg)](https://github.com/ibaranyildiz/wallet-ledger-service/actions/workflows/ci.yml)

A wallet service with virtual balances (no real money), built with Java 21, Spring Boot and PostgreSQL.
Every money movement is written to a **double-entry ledger**, and an account's balance is always
**calculated from its ledger entries**, never stored. Transfers are safe under concurrency
(row locks, taken in a fixed order) and retries are safe (`Idempotency-Key`).
Users log in with a JWT and can only use their own accounts.
Every money movement is also published to **Kafka** through a **transactional outbox**, so other services
hear about each one without Kafka ever being able to block or lose a payment. A separate
**notification service** reads those events (an idempotent consumer with its own database).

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

The notification service writes one log line per notification:
`docker compose logs notification-service | grep Notification`.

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

### Reconciliation

The rules above are enforced when money moves. `ReconciliationJob` also checks the data that is
actually stored, every 10 minutes (first run 30 s after startup), like a bank's end-of-day check.
Each check is one read-only SQL query that counts problems:

| Check | Finds |
|-------|-------|
| `ledger_total` | the whole ledger does not sum to zero |
| `transfer_entries` | a transfer that does not have exactly `-amount` for the sender and `+amount` for the receiver (also catches an entry on the wrong account, which the total cannot see) |
| `negative_balance` | a `USER` account below zero |
| `missing_event` | a transfer without its outbox event |

The result is logged (ERROR when anything is found) and exported as
`wallet_reconciliation_problems{check}` for an alert. There is no "stored balance vs entries" check
because there is no stored balance. On a local database with 226,432 transfers one run took about 0.7 s
and found nothing; a hand-inserted stray entry was reported on the next run.

Tests write broken rows inside a transaction, run the job in the same transaction and roll back,
so the append-only ledger is never polluted.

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

## Notification service

`notification-service/` is a second Spring Boot application with its own Maven build, Dockerfile and
PostgreSQL database. It shares no code and no tables with the wallet service; the only contract between
them is the JSON event on Kafka. It has no public API (only health and metrics, not published by Compose).

For every event it stores a notification for the receiving account ("You received 30.00 from account 54.")
and logs it. A real system would send an e-mail or a push message instead.

- **Idempotent consumer:** Kafka delivers at least once, so the same event can arrive twice. In the same
  transaction as the notification, the service runs
  `INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT DO NOTHING`. 0 rows inserted means the
  event was seen before, and it is skipped. Check and record are one statement, so two copies of the
  service cannot both handle the same event.
- **Offsets after the database:** the Kafka offset is committed only after the database transaction, so a
  crash in between means a redelivery (which the step above ignores), never a lost notification.
- **Errors:** a message that cannot be read (invalid JSON, missing fields) is logged and skipped at once.
  Any other failure, such as the database being down, is retried every second without a limit, so no
  event is skipped; the partition waits.
- **Scaling:** one consumer group (`notification-service`), three listener threads for the three
  partitions. More copies of the service share the partitions (shown on Kubernetes, see below).

Checked on the running stack: after resetting the consumer group to the start of the topic, all 150,595
events were delivered again and handled in about 50 seconds, and not a single notification was added.
During the load test below the consumer lag stayed at 0, and afterwards every one of the 198,134 events
had exactly one notification.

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
  time, money movements, error responses, database connection pool, JVM heap, CPU, outbox events waiting,
  the notification service's consumer lag (events on Kafka it has not handled yet), and reconciliation problems.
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

The table above was measured before the notification service existed. With it, the full stack has five
containers and no longer fits in 2 GB (Linux killed Kafka for lack of memory), so the VM now has **3 GB**.
One warm run there, with the notification service consuming: spread ~692 / s (p95 77 ms), hot account
~335 / s (p95 113 ms), no failed requests, consumer lag 0 at every sample.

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

## Kubernetes (local, kind)

`k8s/` holds plain Kubernetes manifests (no Helm) for the same system, tested on a local
[kind](https://kind.sigs.k8s.io) cluster (Kubernetes 1.37, one node):

| File | What it creates |
|------|-----------------|
| `namespace.yaml` | the `wallet` namespace |
| `postgres.yaml`, `notification-postgres.yaml` | each database as a StatefulSet with its own PersistentVolumeClaim, a headless Service and a Secret with the credentials |
| `kafka.yaml` | one Kafka broker (KRaft) as a StatefulSet with a PersistentVolumeClaim |
| `wallet.yaml` | the wallet service: Deployment, Service, ConfigMap (settings) and Secret (JWT key) |
| `notification-service.yaml` | the notification service: Deployment and ConfigMap (no Service, nothing calls it) |
| `load-test.yaml` | the k6 load test as a Job that runs inside the cluster |

```bash
kind create cluster --name wallet
docker build -t wallet-ledger-service:local .
docker build -t notification-service:local notification-service
kind load docker-image --name wallet wallet-ledger-service:local notification-service:local

# Databases and Kafka first: the wallet service creates the Kafka topic (3 partitions) when it starts.
kubectl apply -f k8s/namespace.yaml -f k8s/postgres.yaml -f k8s/notification-postgres.yaml -f k8s/kafka.yaml
kubectl -n wallet wait --for=condition=Ready pod/postgres-0 pod/notification-postgres-0 pod/kafka-0 --timeout=300s
kubectl apply -f k8s/wallet.yaml -f k8s/notification-service.yaml

kubectl -n wallet port-forward service/wallet 8080:8080   # then http://localhost:8080/swagger-ui.html
kind delete cluster --name wallet                          # removes everything
```

- **Probes:** each service has a startup, a liveness and a readiness probe on Spring Boot's
  `/actuator/health/liveness` and `/actuator/health/readiness` (on the private Actuator port 8081 for the
  wallet service). They need no token; a test checks that. The database is deliberately not part of the
  liveness check: a database outage must not make Kubernetes restart every application pod.
- **Startup budget of 5 minutes:** one pod starts in about 20 s, but after a restart of the whole cluster
  everything starts at once on 2 CPUs. With a 3-minute budget, pods were killed just before they were ready
  and started again from zero: all pods ready after 542 s, with 4–7 restarts each. With 5 minutes: 233 s,
  and no pod was killed by a probe.
- **Memory:** every container has a memory limit, and the JVM sizes its heap from it
  (`-XX:MaxRAMPercentage=50`). There are CPU requests but no CPU limits, so no container is slowed down
  while the node has idle CPU.
- **Configuration:** the same environment variables as in `docker-compose.yml`, from ConfigMaps and Secrets.
  The Secrets hold the same public demo values; a real cluster would fill them from a secret store.
- The notification service reads with one listener thread per copy here (three in Compose), so the
  copies, not the threads, share the three partitions.

**Checked on the cluster** (Apple M1, 8 GB RAM; Colima VM with 2 CPUs and 5 GB RAM running the whole kind node):

- **3 wallet copies and 3 notification copies under the k6 test:** no failed request, and afterwards
  20,727 transfers = 20,727 outbox rows (none waiting) = 20,727 messages on Kafka = 20,727 notifications.
  Three publishers read the same outbox table (`FOR UPDATE SKIP LOCKED`) and no event was sent twice.
  Kafka gave each notification copy one partition (6,978 / 6,941 / 6,808 events, lag 0), and the
  reconciliation job on all three wallet copies found no problems. No container was restarted or killed.
- **Self-healing:** a wallet pod was deleted while another pod in the cluster called the API 5 times a second.
  The Deployment had a new pod ready after 26 s, and all 150 calls succeeded (the other copies answered them).
- **Data survives:** the PostgreSQL pod was deleted. The StatefulSet started a new one in 4 s on the same
  volume: still 20,727 transfers and a ledger total of `0.00`, and the wallet pods kept working without a restart.
- **Highest memory seen (limit):** wallet 456 MiB (512), notification service 324 MiB (384), Kafka 510 MiB (640),
  PostgreSQL 178 MiB (384).

**Throughput: more copies were slower on this machine.** The same k6 test, each setup run more than once
on the same VM in the same session (the Mac was short of memory with a 5 GB VM, so compare these numbers
only with each other, not with the table above):

| Setup | Run | spread | p95 | hot account | p95 |
|-------|-----|--------|-----|-------------|-----|
| Docker Compose | 1st (cold) | 148 / s | 322 ms | 136 / s | 296 ms |
| Docker Compose | 2nd (warm) | 360 / s | 144 ms | 245 / s | 168 ms |
| kind, 1 wallet copy | 1st (cold) | 54 / s | 772 ms | 47 / s | 910 ms |
| kind, 1 wallet copy | 2nd | 102 / s | 439 ms | 74 / s | 525 ms |
| kind, 1 wallet copy | 3rd | 129 / s | 363 ms | 114 / s | 373 ms |
| kind, 3 wallet copies | 1st (two new, cold) | 32 / s | 2.0 s | 39 / s | 1.1 s |
| kind, 3 wallet copies | 2nd | 52 / s | 1.07 s | 35 / s | 1.27 s |

All kind runs had three notification copies. During the runs the VM's CPU was the limit (Linux CPU pressure
`some avg10` = 93%), and the database connections were mostly waiting for the application (`ClientRead`),
not for locks. On one node with 2 CPUs, Kubernetes' own parts (API server, etcd, kubelet) also need CPU,
and three JVMs only share the same two CPUs, with three times the database connections competing for the
same rows. Adding copies helps when they run on more hardware (more nodes); here the measured result is the
opposite, so the cluster demonstrates how the system behaves in Kubernetes, not how fast it is.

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
- **Plain Kubernetes YAML, no Helm:** one environment, so there is nothing to template yet; every
  setting can be read directly in the file.
- **Tests against real PostgreSQL** (Testcontainers), never H2, because locking behaviour is database specific.

## Development

Requirements: Java 21 and Docker. No local PostgreSQL or Kafka is needed:
the tests and the local run start them in containers (Testcontainers).

```bash
./mvnw verify                 # run all tests (108, including concurrency and Kafka tests) and check coverage
./mvnw spring-boot:test-run   # run the app locally with PostgreSQL and Kafka containers
```

**Colima users:** Testcontainers cannot find Colima's Docker socket by default. Add this to `~/.zshrc`:

```bash
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

The tests start PostgreSQL and Kafka containers. In a small Docker VM, stop the Compose stack
first (`docker compose stop`), or the containers may not fit in memory. The whole Compose stack needs
about 3 GB (`colima start --memory 3`).

The notification service is built and tested on its own:

```bash
cd notification-service && ./mvnw verify
```

Colima does not include `docker compose`. Install it with `brew install docker-compose` and add
`"cliPluginsExtraDirs": ["/opt/homebrew/lib/docker/cli-plugins"]` to `~/.docker/config.json`.

CI (GitHub Actions) runs on every push to `main` and on every pull request, with one job for the wallet
service and one for the notification service (in parallel). Each job:

1. `./mvnw verify`: all tests, then a JaCoCo coverage check (the build fails below 90% line coverage;
   the HTML report is kept as a downloadable artifact of the run).
2. Builds the Docker image.
3. Scans the image with [Trivy](https://trivy.dev): the build fails on a HIGH or CRITICAL vulnerability
   that already has a fixed version.

Dependabot opens a pull request every week for outdated Maven libraries, GitHub Actions and Docker images
(for both services).

## Project structure

```
src/main/java/com/walletledger/
  account/   Account entity, controller (accounts, balance, history), service, repository
  ledger/    LedgerService (deposit, transfer, history), Transfer and LedgerEntry entities, ReconciliationJob
  user/      User entity, register and login (AuthController, AuthService)
  outbox/    OutboxEvent entity, OutboxPublisher (sends waiting events to Kafka), Kafka topic
  SecurityConfig.java           which requests need a token, JWT signing key, BCrypt
  GlobalExceptionHandler.java   exceptions -> HTTP status codes
  RequestIdFilter.java          request id for logs, one log line per request
src/main/resources/db/migration/   Flyway migrations V1..V6 (the only way the schema changes)
src/test/java/com/walletledger/    API, concurrency and outbox tests on real PostgreSQL and Kafka
notification-service/              the second service: Kafka consumer, its own database and tests
k8s/                               Kubernetes manifests (tested on a local kind cluster)
monitoring/                        Prometheus configuration, Grafana data source and dashboard
load-test/                         k6 load test
```

## Tech stack

Java 21 · Spring Boot 4 · Spring Data JPA · Spring Security (JWT, BCrypt) · PostgreSQL 18 · Flyway · Apache Kafka 4 (KRaft) · springdoc-openapi ·
Spring Boot Actuator · Micrometer · Prometheus · Grafana · k6 · JUnit 5 · Testcontainers · JaCoCo ·
Docker · Kubernetes (kind) · GitHub Actions · Trivy · Dependabot
