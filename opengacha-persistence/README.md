# opengacha-persistence

Database infrastructure for OpenGacha: transactions, per-player locking, the idempotency store, Flyway migrations and the generated jOOQ classes.

## Using it

All database work goes through `TransactionRunner`:

```java
// one player's data: takes the player's row lock first
runner.inPlayerTransaction(playerId, tx -> {
    return idempotency.execute(tx, key, RequestHash.of(canonicalRequest), () -> doTheWork(tx));
});

// anything that is not tied to one player
runner.inTransaction(dsl -> dsl.fetchCount(REGION));
```

- The work commits when it returns and rolls back when it throws.
- Transactions don't nest. Starting one inside another fails immediately.
- Code that reads or writes player data takes a `PlayerTransaction` parameter. Only the runner can create one, so receiving it proves the player's lock is held.

## Schema conventions

- Every player-scoped table has `region_id` and `player_id`.
- Timestamps are `timestamptz` and come from the application clock, never from `now()`.
- Amounts are `bigint`. Probabilities are integer parts per million.
- Every constraint has a name.
- Append-only tables get no `UPDATE` or `DELETE` grant for the application role.

## Changing the schema

1. Add a migration to `src/main/resources/db/migration` (`V<n>__<name>.sql`). Never edit a migration that has been released.
2. Add the new table's grants to `R__grants.sql`.
3. Regenerate the jOOQ classes (needs Docker):

   ```bash
   ./mvnw -Pcodegen -pl opengacha-persistence -am compile
   ```

4. Commit the migration together with the changes in `src/main/generated`.

The generator (`src/codegen/JooqCodegen.java`) starts a throwaway Postgres, applies all migrations and generates from the result, so the classes always match what the migrations produce.

## Database roles

Two roles keep the application from changing the schema or rewriting history:

| Role | Used by | Can do |
|---|---|---|
| Owner (e.g. `opengacha`) | Flyway migrations: at startup, or with `java -jar <server>.jar migrate` | Everything in the schema |
| Application (e.g. `opengacha_app`) | The running server | Only what `R__grants.sql` grants: no DDL, no `UPDATE`/`DELETE` on append-only tables |

`R__grants.sql` takes the application role's name from the Flyway placeholder `approle`. If that role doesn't exist, the grants are skipped.

**Development with one role:** connect the server as the owner and don't create the application role. Everything works, without the extra protection.

**Two roles:** create the application role, then point the server at both:

```sql
create role opengacha_app login password '...';
```

| Variable | Meaning |
|---|---|
| `OPENGACHA_DB_USER` / `OPENGACHA_DB_PASSWORD` | Application role |
| `OPENGACHA_DB_MIGRATION_USER` / `OPENGACHA_DB_MIGRATION_PASSWORD` | Owner role, used only for migrations |
| `OPENGACHA_DB_APP_ROLE` | Name of the application role for the grants (default `opengacha_app`) |
