# Wallet Ledger Service

> **Work in progress.** This project is being built step by step. The roadmap below shows what is done.

A wallet service with virtual balances, built with Java 21 and Spring Boot.
Every money movement is stored as entries in a double-entry ledger, and an
account's balance is always the sum of its entries.

## Roadmap

- [ ] 1. Project skeleton
- [ ] 2. Accounts
- [ ] 3. Ledger and deposit
- [ ] 4. Transfer (without locking)
- [ ] 5. Locking for concurrent transfers
- [ ] 6. Idempotency
- [ ] 7. Transaction history and pagination
- [ ] 8. Docker, CI and full README
