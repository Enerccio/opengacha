# opengacha-wallet

Currencies (design §5.1, §5.2, §8.1): the append-only ledger, cached balances, currency lots with
paid/free attribution and a configured spend order, caps and overflow, expiry, scope end and
reconciliation.

```java
Wallet wallet = new Wallet(clock, random);
runner.inPlayerTransaction(player, tx -> wallet.grant(tx, Grant.paid(PREMIUM, 60, orderId, Platform.APPLE, unitPrice)));
runner.inPlayerTransaction(player, tx -> wallet.grant(tx, Grant.free(STAR, 10, SourceType.PULL_REWARD, pullRef)));
SpendResult spent = runner.inPlayerTransaction(player, tx -> wallet.spend(tx, Spend.of(PREMIUM, 1600, SourceType.PULL, batchRef)));
spent.funding();                 // [premium_free 1000, premium_paid 600], in spend order
spent.split(tenPullsOf160);      // per pull, for pull events (§8.2)
```

Every method takes a `PlayerTransaction`, so it runs under the player's lock, inside the caller's
transaction: a pull's cost, its rewards and its results commit together or not at all.

## Data

| Table | What it holds |
|---|---|
| `currency` | Definitions imported from the catalog's `currencies:` section. Never deleted; kind and scope never change. |
| `ledger` | Append-only. Every change: delta, balance after, reason (`GRANT`, `SPEND`, `EXPIRY`, `SCOPE_END`, `CONVERSION`, `REFUND`), source type and reference. |
| `balance` | The cached balance per player and currency, rebuildable from the ledger. Never negative. |
| `currency_lot` | Where currency came from: `PAID`/`FREE`, grant class (`INTERNAL` for testers, streamers, staff), source, platform, unit value, expiry. Only `remaining` changes, and only downwards. |
| `lot_consumption` | Append-only. Which lots each spend, expiry or conversion drew from. |
| `currency_scope_end` | Append-only. When a scoped currency ended in a region. |

Invariant: for every player and currency, Σ lot remaining = cached balance = Σ ledger deltas.
`Reconciliation.check` lists mismatches; `rebuildBalances` restores balances from the ledger.

## Grants

- **Idempotent per source:** the same source type and reference grant a currency to a player once
  (a unique index enforces it). A repeat returns the first result with `replayed` set. A source
  that grants one currency twice for the same cause must add the amounts or use two references.
- **Paid** lots come only with a unit value and a platform, and only for a `premium` currency.
- **Caps:** the part of a grant above the cap is converted (`on_overflow: convert`, with a ratio
  such as `1:10`; a remainder smaller than one step is lost) or discarded. Either way the grant's
  ledger entry records the overflow, so nothing disappears silently. Conversions are FREE lots in
  the same ledger transaction.
- A grant fails for a deprecated currency, or one whose scope ended in the player's region.
- Lots are not merged: one lot per grant keeps every source traceable.

## Spends

Lots are drawn in the currency's `spend_order`, by default `free_expiring, free, paid`:
expiring free lots soonest first, then other free lots oldest first, then paid lots (expiring
first, then oldest). Lots past their expiry are never spent, even before the expiry job has run.
`Restriction.PAID_ONLY`/`FREE_ONLY` limit a spend to one kind. If the usable lots hold too
little, the spend fails with `InsufficientFunds` (required and available) and nothing changes.

## Expiry and scope end

`WalletJobs.expireDue` expires lots past their expiry, one player per transaction; the server runs
it every `opengacha.wallet.expiry-interval` (5 minutes). `WalletJobs.endScope(currency, region,
actor, reason)` ends a scoped currency in a region and applies its `on_scope_end` to every holder:
`convert` (to another currency at a ratio), `expire`, or `keep`. Both jobs are idempotent per lot,
so they can be rerun or run on several servers at once.

## HTTP API (opengacha-server)

| Request | Returns |
|---|---|
| `GET /me/wallet` | `{balances: [{currency, amount, paid, free, expiring_soon, next_expiry}]}`; `expiring_soon` looks `opengacha.wallet.expiring-soon` (7 days) ahead |
| `GET /me/wallet/history?limit=50` | `{entries: [{currency, delta, balance_after, reason, source, overflow, at}]}`, newest first, at most 200 |

## Configuration

```yaml
currencies:
  premium:       { kind: premium }                       # paid and free lots
  exchange_star: { kind: standard }
  spark_limited:
    kind: token
    scope: { type: pool, pool: limited_char }            # global | tag | pool | banner
    cap: 300
    on_overflow:  { action: convert, to: exchange_star, ratio: "1:10" }   # convert | discard
    on_scope_end: { action: convert, to: exchange_star, ratio: "1:10" }   # convert | expire | keep; required
    spend_order: [free_expiring, free, paid]             # optional; this is the default
```

The config loader checks each currency (a premium currency has no scope or cap, a cap needs
`on_overflow`, a scoped currency needs `on_scope_end`, conversion targets exist, overflow
conversions don't loop). `BundleChecks`, run on catalog import, checks that every currency a reward
rule grants exists and fits the banners using it, and that every `funded_by` source is real.

## Refunds and debt

`Wallet.refund` takes back what is left of a purchase's lots and reports what was spent; `addDebt`
turns that into a `debt`. The balance never goes below zero: the debt is stored beside it, so lots,
balance and ledger still add up, and the net balance is `amount - debt`. Any grant the debt's terms
allow pays it down in the same transaction, as a `SPEND` with source `DEBT`. `requireNoDebt` refuses
what the debt blocks. The policy behind this is in opengacha-payments.
