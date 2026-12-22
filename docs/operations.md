# Operating OpenGacha

From installation to upgrades. To just try it out, use the [starter game](../examples/starter/README.md) instead.

## What you need

- **PostgreSQL 18.** It holds everything that matters.
- **Valkey 9** (or Redis) for sessions and rate limits. If its data is lost, players log in again; nothing else is lost.
- **One or more servers**, all doing the same work. Any of them can stop at any time: clients retry with the same idempotency key and get the same answer.
- **A reverse proxy** that terminates TLS. The server itself speaks plain HTTP.

## Install

**1. Create the database** with two roles. The server's own role cannot change the schema or rewrite history.

```sql
create role opengacha login password '...';
create role opengacha_app login password '...';
create database opengacha owner opengacha;
```

**2. Build an image**, with the console or without:

```bash
docker build -t opengacha --build-arg MODULE=opengacha-console .
```

`MODULE=opengacha-server` leaves the console out. Without Docker, `./mvnw -Pproduction package` makes `opengacha-server/target/opengacha-server-<version>-exec.jar` and `opengacha-console/target/opengacha-console-<version>.jar`, which need Java 25. The console starts outside Maven only if it was built with `-Pproduction`.

**3. Configure.** Connections come from environment variables:

| Variable | Default | |
|---|---|---|
| `OPENGACHA_DB_HOST`, `_PORT`, `_NAME` | `localhost`, `5432`, `opengacha` | |
| `OPENGACHA_DB_USER`, `_PASSWORD` | `opengacha`, empty | The application role: `opengacha_app` |
| `OPENGACHA_DB_MIGRATION_USER`, `_PASSWORD` | the same as above | The owner role, for migrations only |
| `OPENGACHA_DB_MIGRATE_ON_STARTUP` | `true` | `false` when you migrate as a step of its own |
| `OPENGACHA_DB_POOL_SIZE` | `20` | Connections per server; all servers together must fit into Postgres's `max_connections` |
| `OPENGACHA_DB_POOL_TIMEOUT` | `5000` | Milliseconds to wait for a connection before answering 503 |
| `OPENGACHA_VALKEY_HOST`, `_PORT`, `_PASSWORD` | `localhost`, `6379`, empty | |
| `OPENGACHA_PORT` | `8080` | |
| `OPENGACHA_FORWARD_HEADERS` | `none` | `native` behind a reverse proxy, see below |

Everything else goes into `application.yml`, mounted at `/app/config/application.yml` in the container or in `config/` next to the jar. [application.yml](../opengacha-server/src/main/resources/application.yml) describes every setting in comments. The minimum is a region, and usually an admin:

```yaml
opengacha:
  regions:
    - { id: 1, code: europe, timezone: Europe/Berlin }   # ID and code can never change
  admin:
    users:
      alice: { token-sha256: [...], roles: [ADMIN] }      # printf %s "$TOKEN" | shasum -a 256
      bob: { token-sha256: [...], roles: [ADMIN] }        # approvals need two people
```

Admins can also sign in as database users, with your own token service, or through Entra ID, Active Directory or CAS: see [staff-login.md](staff-login.md). Players log in through an identity provider: see [opengacha-account](../opengacha-account/README.md).

**4. Migrate, then start.** This updates the schema and exits:

```bash
docker run --rm --env-file migrate.env opengacha migrate
```

`migrate.env` needs the `OPENGACHA_DB_*` variables with the owner role. The servers then run with `OPENGACHA_DB_MIGRATE_ON_STARTUP=false` and only the application role's password.

Send traffic to a server once `GET /actuator/health/readiness` answers 200. Use `/actuator/health/liveness` to restart one that hangs. On `SIGTERM` a server finishes its requests for up to 30 seconds.

## Before players come

- [ ] `opengacha.auth.dev-identities`, `opengacha.payments.fake-stores` and `opengacha.console.demo-store` are off. The server warns at startup about the first two.
- [ ] The servers use the application role, not the owner.
- [ ] The proxy serves TLS and does **not** forward `/admin`, `/internal`, `/actuator` and `/console` from the internet.
- [ ] `OPENGACHA_FORWARD_HEADERS=native`, the proxy has a private address, and clients cannot reach the servers past it. Otherwise all players appear to share the proxy's address, and 100 wrong promo codes from anyone lock everybody out of redeeming for a while.
- [ ] `opengacha.limits.address-requests-per-minute` limits logins and new accounts per address. Leave room for many players behind one mobile network address.
- [ ] Everybody has the same name in every [staff login](staff-login.md) they can use, or they could approve their own work.
- [ ] Console passwords are `{bcrypt}` hashes. Secrets come from your secret store, not from the repository.
- [ ] Backups run, and you have restored one.
- [ ] The alerts below are set up.

## Upgrade

1. Read [CHANGELOG.md](../CHANGELOG.md) and take a backup.
2. Run `migrate` with the new version. If it fails, a migration has rolled back; the old servers go on.
3. Replace the servers. To be safe, stop the old ones first: until 1.0 we don't promise that an old version works on a new schema.

Migrations only go forward. Going back to an old version means restoring the backup.

## Back up and restore

Back up Postgres; Valkey needs no backup. Use continuous archiving (`pg_basebackup` with WAL archiving, or your provider's point-in-time recovery), because a nightly dump loses a day of purchases.

After restoring:

1. Start one server that players cannot reach.
2. Check `opengacha.reconciliation.mismatches`: it must be 0.
3. Purchases made after the backup's point are missing. Apple and Google purchases come back when the client sends their receipt again. For your own web shop, send its messages again; repeats are safe.
4. Event receivers may see event IDs a second time, for other events. Tell them the time you restored to.

## Add a region

Add it to `opengacha.regions` on every server with a new `id` and `code`, and restart. Published banners don't open there by themselves: a banner gets its regions when it is published, so publish new banners for it. Each region has its own accounts, balances and pity.

One deployment can serve several regions. For data residency, run one deployment with its own database per region, and give every region a different ID across all of them.

## Watch

Metrics are at `/actuator/prometheus` and need an admin token (`Authorization: Bearer`); a `VIEWER` is enough.

| Alert when | Because |
|---|---|
| `opengacha_reconciliation_mismatches > 0` | Balances and ledger disagree. Look at once |
| `abs(opengacha_rates_deviation) > 6` | Pulls don't match the published odds |
| `opengacha_overdue` keeps growing | A background job is stuck, or no server runs it |
| `opengacha_events_waiting_age_seconds > 900` | An event receiver is down |
| `http_server_requests_seconds_count{status="503"}` grows | The database cannot keep up |
| No server answers `/actuator/health/readiness` | |

Every response has an `X-Request-Id`, which is also on each log line of that request.

## How much it handles

One server with 20 connections, 64 players sending requests without a pause. Postgres and Valkey ran in a virtual machine with 4 cores on the same laptop as the server and other programs, so take this as a rough lower bound:

| Request | Per second | Median | 99 % within |
|---|---|---|---|
| Wallet | 1500 | 37 ms | 114 ms |
| Single pull | 255 | 203 ms | 938 ms |
| Ten-pull | 147 (1470 pulls) | 419 ms | 726 ms |
| Shop purchase | 373 | 163 ms | 283 ms |
| Mail claim | 498 | 123 ms | 244 ms |

The database is the limit, so give it fast disks and cores before adding servers. Measure your own setup:

```bash
./mvnw -pl opengacha-server -am test -Dtest=LoadTest -Dsurefire.failIfNoSpecifiedTests=false -Dload.players=64
```

`-Dload.servers=2` runs several servers, and `-Dload.statements=true` lists the SQL of each request.

The tables `ledger`, `pull`, `acquisition` and `idempotency` only ever grow. Plan storage for them; there is no archiving yet.
