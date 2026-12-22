# opengacha-gacha

The pull transaction (design §10), pity state (§5.3) and pull history (§5.4).

```java
Gacha gacha = new Gacha(clock, rolls, ids, banners, wallet, inventory);
PullBatch batch = runner.inPlayerTransaction(player, tx -> gacha.pull(tx, new BannerId("limited_aria_2027_01"), 10));
```

## One pull request, one transaction

Under the player's lock, in the caller's transaction, all or nothing:

1. **Banner.** Resolved for the player's region at server time, with the published rate table
   version bound to it (and its reward rules). A banner that is not live, or paused, is a `409`.
2. **Cost.** The banner type's `cost` options are tried in order: as many pulls as possible are
   paid with the first (say tickets), the rest with the next (say premium currency). Nothing is
   spent unless every pull can be paid (`422 insufficient_funds` otherwise). Each spend draws lots
   in its currency's spend order, and `SpendResult.split` attributes the funding to each pull.
3. **Rolls.** The pure engine's `PullRunner` runs the batch: main roll, reward rules, secondary
   rolls, depth first. The roll random source is used for nothing else, so for the same seed the
   service draws exactly what the engine alone would; the test suite checks this.
4. **Rewards and items.** Rule currency is granted as FREE `PULL_REWARD` lots, rule items and
   every rolled item go through `Inventory.acquire` (`NEW`, `DUPLICATE`, `MAXED_CONVERTED`).
   Items of a category without acquisition rules (an empty "nothing" result) are not acquired.
5. **History and pity.** One `pull` row per roll, main or secondary, with the rate table version
   and hash, pity before and after, the cost and its paid/free attribution, and the acquisition;
   one `pull_reward` row per rule grant. Pity counters are saved per pity pool.

Ledger entries and acquisitions carry `pull:<pull_id>`; the spends carry `batch:<batch_id>`.

**Idempotency is the caller's:** the server wraps `pull` in `IdempotencyStore.execute` with the
request's key, in the same transaction, so a retry returns the stored response.

## Pull cost

```yaml
banner_types:
  limited_character:
    tags: [limited, character]
    pity_pool: limited_char
    cost: [{ currency: ticket_limited, amount: 1 }, { currency: premium, amount: 160 }]
    pull_counts: [1, 10]          # optional; [1, 10] if left out
```

The catalog keeps the pricing per banner type (`banner_type_pricing`, `banner_type_cost`), replaced
on import; every pull records what it actually paid.

## Targets

On a banner whose rate table has a `targeted` distribution, the player can aim at one featured item. Each other result of that tier adds a point, and with enough points the next one is the target. The target is stored per pity pool, where its points are. Choosing another one sets the points to 0. Without a target, the banner works like a plain rate-up and points don't change. Every pull records the target it was made with.

## HTTP API (opengacha-server)

| Request | Returns |
|---|---|
| `GET /banners` | Banners in the player's region not yet ended: status, schedule, rate table, cost, pull counts |
| `GET /banners/{id}/rates` | The odds disclosure in effect now (JSON and Markdown), its rate table and content hash |
| `GET /banners/{id}/target` | What the player may aim at, what they do aim at, and the points towards it |
| `POST /banners/{id}/target {item}` | Aims at an item, or at nothing with `null`. Another target starts its points again |
| `POST /gacha/pull {banner_id, count, idempotency_key}` | Payments and every roll with its outcome, rewards and secondary rolls |
| `GET /me/pity` | Pity counters per pity pool (counters at 0 are left out) |
| `GET /me/pulls?limit=100` | Pull history, newest first, at most 500 |

`opengacha.gacha.disclosure-funding` (for example `premium_paid: 160`) says how a typical pull is
paid for when disclosures are computed.
