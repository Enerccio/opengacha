# OpenGacha

An open-source, self-hostable, game-agnostic **gacha and game economy backend**.

> **Status: early development.** The foundation and the roll engine are in place: shared value types, database transactions with per-player locking, idempotency, migrations, region configuration, error responses, test support, CI, a pure roll engine with pity, guarantees, rate-ups, splits, targeted picks and exact odds, pull reward rules with secondary rolls, a simulator for exact long-run rates and Monte Carlo, rate table and banner configuration in YAML with validation, content hashing, a pity compatibility diff and a generated odds disclosure, and a catalog that stores it with approval, publish-and-freeze versioning, per-region schedules, a kill switch and rate bindings with disclosure history, player accounts with pluggable login providers, sessions and an audited account log, a wallet with an append-only ledger, paid/free currency lots, a configured spend order, caps, expiry and reconciliation, an inventory with versioned new/duplicate/maxed acquisition rules and a single audited grant path with per-source policies, and the gacha service: the all-or-nothing pull transaction with tickets-first payment, pity, reward rules, secondary rolls, pull history, idempotent retries and a player API for banners, odds, pulls and pity, and exchange shops with versioned offers, featured-item picks, per-player limits that reset at the region's daily reset, and availability tied to time windows or live banners. An optional web console covers catalog import and approval, player lookup and grants, and a demo store for trying the player side. Store purchases are verified (Apple, Google, or your own web shop) and credited once, and refunds and chargebacks follow a configurable clawback policy with debts, grace periods and repeat rules. In-game prices carry real-money estimates from a versioned price catalog, and jurisdiction policies decide what is shown and what minors, or players who opted out, may pay for. Rewards also come from mail campaigns, promo codes, other game services through an internal API, and chests and world drops that are never lost by accident. Every change records an event that is delivered to webhooks or the log, operators have an HTTP API with roles, limits and a second person's approval, and metrics compare pulls with their published odds and balances with the ledger. Hardening for production comes next. Nothing is production-ready yet.

## What it will be

Most gacha games rebuild the same backend: rolls with pity, rate-up banners, currencies, duplicate conversion, exchange shops, refunds, odds disclosure. The existing open-source options are generic game backends with no gacha logic, small roll libraries, or reimplementations of specific commercial games.

OpenGacha aims to be a complete, server-authoritative backend in which the gacha mechanics are **configuration, not code**.

### Planned features

**Gacha engine**
- Rarity tiers with soft and hard pity: linear or table-defined curves, and integer probabilities (no floating point).
- Rate-up banners: 50/50, 75/25 or guaranteed, with or without a guarantee after a loss, and player-selected targets.
- Item categories (characters, weapons, …) with their own pity, distributions and duplicate rules.
- Shared pity pools and banner types, so pity carries over between banners that share a pool.
- Secondary rolls: extra sub-gachas triggered by the result of the main roll.
- A pure, deterministic roll engine. The same code runs in production, in tests and in the simulator.

**Economy**
- An append-only ledger, with paid and free currency tracked separately.
- Currency lots that answer "whose money was spent", for refunds, revenue accounting and prepaid-balance reporting.
- Per-pull rewards (spark/mileage points, per-rarity currency), configured as rules over pull events.
- Duplicate and max-copy conversion through a single item acquisition path, shared by every reward source.
- Exchange shops: buy featured units with spark currency, or standard items with exchange currency.
- Other reward sources, each with its own grant limits: promo codes, admin grants, mail and compensation campaigns, service-to-service grants.

**Safety, compliance and operations**
- Rate tables and reward rules are **versioned and frozen when published**. Changes are new versions, with approval and an audit trail.
- Every pull records the exact config version it used, so any pull can be replayed and compensated precisely.
- Odds disclosures are generated from the same config the engine runs.
- A Monte Carlo simulator and exact effective-rate calculation run on every publish.
- Every operation that touches money or rewards is idempotent, and rewards are persisted the moment they're earned.
- Server-side store receipt validation, plus handling of refunds and chargebacks.
- Server regions, each with its own economy, timezone and daily reset, plus per-region config overlays. Regions can run in one deployment or as one deployment per region, for data residency.
- Real-money price estimates for anything priced in paid currency, computed from the store pack catalog (no-discount reference price, chained through currency conversions). This includes expected and worst-case cost per banner.
- Jurisdiction policies, e.g. for the EU's virtual currency principles and the proposed Digital Fairness Act: price display, minors, and opting out of paid random rewards. Every check always runs internally and is visible to admins; configuration controls only what players see and what is enforced.

## Architecture

A modular monolith: one deployable server built from independent Maven modules. The gacha math has no dependency on the database or the framework, so it can also be used as a standalone library.

| Module | Responsibility |
|---|---|
| `opengacha-common` | Shared value types: typed IDs, fixed-point amounts, errors, clock |
| `opengacha-engine` | Pure roll engine and pull reward rule evaluator |
| `opengacha-simulator` | Monte Carlo simulation and exact effective rates |
| `opengacha-config` | Rate table configuration: parsing, validation, hashing, odds disclosure |
| `opengacha-persistence` | Database infrastructure, transactions, migrations |
| `opengacha-account` | Accounts, authentication, sessions |
| `opengacha-catalog` | Versioned game data: categories, items, pools, banners |
| `opengacha-wallet` | Ledger, currency lots, spend order, reconciliation |
| `opengacha-inventory` | Owned items, new / duplicate / maxed handling |
| `opengacha-rewards` | Single grant path, pending rewards, drops, mail, compensation |
| `opengacha-gacha` | Banners, pity state, the pull transaction |
| `opengacha-promo` | Promo code campaigns and redemption |
| `opengacha-shop` | Exchange shops |
| `opengacha-payments` | Store receipt validation, refunds, chargebacks |
| `opengacha-pricing` | Store pack catalog, real-money price estimates, jurisdiction policies |
| `opengacha-audit` | Transactional outbox, analytics and audit events |
| `opengacha-admin` | Publishing, approvals, player lookup, compensation |
| `opengacha-server` | Spring Boot application: wiring, HTTP API, configuration |
| `opengacha-console` | Optional web console (Vaadin) on top of the server, with a demo store |
| `opengacha-testing` | Shared test fixtures |

**Stack:** Java 25, Spring Boot 4 (only in the server module), PostgreSQL 18, jOOQ, Flyway, Valkey (Redis-compatible, for rate limiting and cache only), virtual threads, Testcontainers.

## Getting started

### Requirements

- JDK 25 or newer
- Maven 3.9 or newer (optional: the included `./mvnw` wrapper downloads it)
- Docker (for the development services and the integration tests)

### Build and test

```bash
./mvnw verify
```

The integration tests start throwaway PostgreSQL and Valkey containers through Testcontainers.

If you use **Colima**, point Testcontainers at its socket in `~/.testcontainers.properties`:

```properties
docker.host=unix:///Users/<you>/.colima/default/docker.sock
```

### Run locally

To run the server against throwaway containers, with no setup:

```bash
./mvnw -pl opengacha-server -am spring-boot:test-run
```

To run it against your own services, first start PostgreSQL and Valkey:

```bash
docker compose up -d
```

Then run the server with the `dev` profile:

```bash
./mvnw -pl opengacha-server -am spring-boot:run -Dspring-boot.run.profiles=dev
```

To see it working, run the optional web console instead, with development users and a demo store: see [opengacha-console/README.md](opengacha-console/README.md).

Regions are configured under `opengacha.regions` (at least one is required; the `dev` profile defines one).

Connection settings come from environment variables (`OPENGACHA_DB_HOST`, `OPENGACHA_DB_PASSWORD`, `OPENGACHA_VALKEY_HOST`, …), which default to localhost. With the `dev` profile, machine-specific settings can also go in `~/.config/opengacha/application-local.yml`, outside the repository.

### Changing the database schema

The schema changes only through Flyway migrations, and the type-safe SQL classes generated from them are committed. See [opengacha-persistence/README.md](opengacha-persistence/README.md) for the steps and the database roles.

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
