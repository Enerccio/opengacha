# opengacha-inventory

A player's items, and the one path every item takes into an account (design §8.4).

```java
Inventory inventory = new Inventory(clock, wallet);
ItemAcquired result = inventory.acquire(tx, new ItemId("char_aria"), SourceType.PULL, new SourceRef(pullId));
result.outcome();       // NEW | DUPLICATE | MAXED_CONVERTED
result.copiesBefore();  // 6
result.copiesAfter();   // 7
result.grants();        // currency for the duplicate, through the wallet
```

## Acquisition rules

Each item category names its acquisition rules; the rules give, per rarity with per-item
overrides, the most copies an account keeps and what a further copy grants:

```yaml
categories:
  character: { acquisition: { ref: acq_character } }

acquisition_rules:
  acq_character:
    version: 2                            # a change needs a new version
    by_rarity:
      5:
        max_copies: 7                     # optional; no limit if left out
        on_duplicate: { grant: { currency: exchange_star, amount: 10 } }
        on_maxed:     { convert: true, grant: { currency: exchange_star, amount: 25 } }
    overrides:
      char_aria: { on_maxed: { grant: { currency: exchange_star, amount: 40 } } }   # merged over the 5★ rule
```

- The first copy is `NEW`. A later copy up to `max_copies` is `DUPLICATE` and grants
  `on_duplicate`. A copy beyond it is `MAXED_CONVERTED`: it is not kept, and grants `on_maxed`.
- `grant` is one `{currency, amount}` or a list of them.
- The catalog stores each version as rows (`acquisition_rules_version`, `acquisition_rule`,
  `acquisition_rule_grant`), append-only. The **highest imported version is in force**; importing
  an older one, or changed content under an existing version, is refused.
- On import, every item in a category with rules must have one (by rarity or override), and every
  granted currency must exist.

## Behaviour

- `acquire` runs in the caller's transaction under the player's lock and writes at once, so in a
  ten-pull the second copy is already a duplicate and the eighth converts.
- Every acquisition is logged in the append-only `acquisition` table with its source, outcome,
  copies before and after, and the rules version used, so any outcome can be replayed.
- Currency is granted through the wallet as FREE lots with `source_type = ACQUISITION` and
  `source_ref = acquisition:<id>`; the acquisition row points on to the original source.
- `acquire` is not idempotent by itself: one source may give several copies. Callers make the
  whole operation idempotent (a pull's idempotency key, a grant record).

## HTTP API (opengacha-server)

`GET /me/inventory` → `{items: [{item, category, rarity, copies, first_acquired_at}]}`.
