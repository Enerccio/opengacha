# opengacha-testing

Test support shared by all OpenGacha modules. Add it with `test` scope.

## Database tests

Annotate a test class with `@PersistenceTest`. Every test starts with an empty, fully migrated Postgres schema. No Spring context is involved, so the tests start fast.

```java
@PersistenceTest
class WalletTest {

    @Test
    void creditsThePlayer(TransactionRunner runner, TestData data, MutableClock clock) {
        PlayerId player = data.player();

        runner.inPlayerTransaction(player, tx -> ...);
    }
}
```

Test methods and `@BeforeEach`/`@AfterEach` methods can take these parameters:

| Parameter | What you get |
|---|---|
| `TransactionRunner` | Runs transactions as the **restricted application role**, like the real server. A test fails if the code does something that role may not do. |
| `TestData` | Creates regions and players. IDs count up from 1 in every test. |
| `MutableClock` (or `Clock`) | The test's clock. It starts at `2027-01-15T11:00:00Z` and only moves when the test moves it. `TestData` uses the same one. |
| `DSLContext` | Autocommit access as the schema owner, for checks and setup. |
| `PostgresFixture` | Everything else, such as the owner's transaction runner. |

One Postgres container (started through Testcontainers) is shared by the whole test run. Because the tests share a database, don't run database tests in parallel with each other.

## Deterministic randomness

- `ScriptedRandom.of(5_999, 0)` returns exactly those values, in order. It fails if the code asks for more values than were scripted, or for a value outside the requested bound. Call `assertExhausted()` to check that every scripted value was used.
- `new SeededRandom(42)` gives a reproducible pseudo-random sequence, for simulations and statistical tests.

## Why the persistence tests live here

`opengacha-testing` depends on `opengacha-persistence`, so the persistence module can't use this fixture in its own tests. Its concurrency tests (`PlayerLockConcurrencyTest`, `IdempotencyConcurrencyTest`) are therefore in this module's test folder.
