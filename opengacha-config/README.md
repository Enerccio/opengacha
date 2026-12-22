# opengacha-config

Rate tables, pools and reward rules as YAML. This module parses them into the engine model, checks
them, hashes them, compares versions, and generates the player-facing odds disclosure. It has no
database and no Spring; the catalog stores what it parses.

```java
LoadedConfig config = ConfigLoader.load(ConfigSource.of(Path.of("rates/limited_char.yaml")), ...);
ConfiguredTable table = config.rateTable("limited_char", 1);   // RateTable + pinned RewardRuleSet + hash
PityDiff diff = PityDiff.compare(oldTable, table.table());      // what players lose or gain
Disclosure odds = Disclosure.of(table, banner, config.itemCatalog(), funding);
String json = DisclosureRenderer.json(odds);                    // GET /banners/{id}/rates
String md = DisclosureRenderer.markdown(odds);
```

Complete examples are in [src/main/resources/opengacha/examples](src/main/resources/opengacha/examples). They describe
exactly the reference tables the engine tests build in code, and a test checks that they do.

## Files

A file holds one or more YAML documents separated by `---`. Each document is a mapping with any of
these sections. Definitions can refer to each other across files and documents.

| Section | Holds |
|---|---|
| `categories` | `id: { acquisition?: { ref: rules_id } }` |
| `items` | `id: { category, rarity, tags?: [..] }` |
| `pools` | `id: { items: [item, or { item, weight }] }` |
| `pity_pools` | `id: { tags?: [..], counters: [..] }`: the counters a table may use |
| `rate_table` | one rate table (below) |
| `reward_rules` | one reward rule set (below) |
| `banner_types` | `id: { pity_pool, tags?: [..] }`; the tags must be a subset of the pool's |
| `banner` | one banner (below) |
| `store_products` | the products sold for real money and what they grant (see opengacha-payments) |
| `price_catalog` | what those products cost per platform and currency (see opengacha-pricing) |
| `jurisdiction_policies` | what players in a jurisdiction see and may do (see opengacha-pricing) |
| `mail_campaign`, `promo_campaign` | rewards for many players, claimed from the inbox or with a code (see opengacha-rewards, opengacha-promo) |
| `drop_types` | chests and world drops (see opengacha-rewards) |

IDs are lower-case slugs. Numbers may use `_` (`1_000_000`). Rates and shares are in parts per
million.

## Rate table

```yaml
rate_table:
  id: limited_char
  version: 1
  pity_pool: limited_char
  weight_scale: 1_000_000              # optional; only ppm is supported
  long_run_rates: exact                # optional: exact (default) or simulated, for tables too large to solve
  tiers:                               # any order; sorted by rarity, highest first
    - rarity: 5
      base: 6_000                      # or `remainder` (the lowest tier only)
      pity:                            # optional
        counter: since_5
        hard: 90                       # optional; this pull and later give this tier or better
        curve: { type: linear, start: 74, step: 60_000 }   # or none, or table: { rates: { 74: 66_000, ... } }
      resets: [since_5, since_4]       # counters a hit resets
    - { rarity: 3, base: remainder }
  distribution:                        # one entry per tier, by rarity
    5:
      strategy: rate_up
      featured_share: 500_000
      guarantee: { counter: lost_5050, after_losses: 1 }   # optional
      featured: [char_aria]            # or [{ item, weight }]
      off_rate: { ref: pool_standard_5 }                   # or { exclude_featured?, pools: [{ pool, weight }] }
    3: { strategy: uniform, pool: { ref: pool_weapons_3 } } # or pools: [{ pool, weight }]
  reward_rules: { id: std_pull_rewards, version: 3 }        # optional, pinned
```

Other strategies:

```yaml
strategy: targeted                     # the player picks a target among the featured items
points: { counter: w_fate, to_guarantee: 1 }
inner: { featured_share: 750_000, featured: [..], off_rate: .. }   # a rate_up; `strategy` may be left out

strategy: split                        # e.g. characters or weapons, then a pool
prioritized: false                     # optional
branches:
  - id: character
    share: 500_000
    categories: [character]            # optional; every item below must be in these categories
    guarantee: { counter: no_char, after_losses: 2 }     # optional catch-up
    then: { strategy: uniform, pool: { ref: pool_standard_5 } }
```

## Reward rules

```yaml
reward_rules:
  id: std_pull_rewards
  version: 3
  max_roll_depth: 1                    # optional
  groups:
    - id: rarity_value
      match: first                     # or all
      rules:
        - when: { rarity: 5 }          # optional; omitted means always
          grant: { currency: exchange_star, amount: 10 }   # or { item, count? }, or a list
        - when: { not: { rarity: 5 } }
          roll: { table: { id: cosmetic_roll, version: 1 } }   # uses that table's own pinned rules
```

Conditions: `banner_tag`, `category`, `rarity` (a number, or `{ min?, max? }`), `item`, `item_tag`,
`featured` (bool), `guarantee_used` (bool), `pity_triggered` (`none`, `soft`, `hard`, or a list),
`funded_by` (`{ any_of: [..] }` or `{ all_of: [..] }`), `all: [..]`, `any: [..]`, `not: ..`. Several
keys in one mapping must all hold.

## Banners

```yaml
banner:
  id: limited_aria_2027_01
  base:
    banner_type: limited_character       # decides the pity pool; the rate table must use the same one
    tags: [aria]                         # reward rules see these plus the type's tags
    rate_table: { id: limited_char, version: 1 }
    schedule: { start_local: "2027-01-15T11:00", end_local: "2027-02-05T17:59" }   # or start / end with an offset
  overlays:                              # per region code; anything left out keeps the base
    europe: { schedule: { start_local: "2027-01-16T11:00" } }
    china:  { enabled: false }
```

`start_local` and `end_local` are wall-clock times that each region resolves in its own timezone;
`start` and `end` (e.g. `2027-01-15T02:00:00Z`) are the same instant everywhere.

A set of files loaded together is a **bundle**: every reference must resolve inside it.

## Checks

Everything is checked and every problem is reported at once, each with its file, line, column and
path:

```
limited_char.yaml:14:47: rate_table(limited_char v1).tiers[0].pity: unknown key 'hrad'
limited_char.yaml:22:7: rate_table(limited_char v1).distribution.5: items char_x, char_y are rarity 4, but are in tier 5
```

- Unknown keys, missing keys, wrong types and out-of-range numbers.
- Unknown items, pools, categories, pity pools, tables and rule sets; duplicate definitions.
- Item rarity matches its tier; split branches only hold their categories.
- Reference cycles between rule sets and tables, and roll depth against `max_roll_depth`.
- Every check of the engine (rates add up, counters declared and used once, pity sanity, ...),
  pointed at the tier it is about.

## Content hash

`ContentHash` is the SHA-256 of a canonical JSON form of the resolved model, not of the text.
Formatting, comments, key order and how a reference was written don't change it; any change to a
roll or a reward does. Order is kept where the engine depends on it (tiers, branches, featured
items, pool entries, rules) and sorted where it doesn't (counters, resets, tags). A table's hash
covers its pinned rules and every secondary table they roll.

## Snapshots

`ConfigWriter.snapshot(table, config)` writes one rate table as a self-contained YAML file: the
table, its pinned rules, every secondary table they roll, and the items, categories, pools and pity
pools all of them use. Loading a snapshot gives the same model and the same content hash. The
catalog stores published versions this way, so they never depend on catalog data that changes
later.

## Pity compatibility diff

`PityDiff.compare(before, after)` lists what a new version changes for players, who keep their
counters (design §9.3). Each change is `NEUTRAL`, `FAVOURABLE` or `UNFAVOURABLE`; rates are compared
pull by pull up to hard pity. Removed counters, a new pity pool, later or lower pity, stricter
guarantees and a lower featured share are unfavourable and need confirmation at publish.

## Disclosure

`Disclosure.of` builds the odds a player is told from the same table the engine rolls: base and
long-run rate per tier, pity, featured share, exact per-item chances, pulls to the featured item
(mean, median, p90, p99, worst case), extra rolls with their trigger and per-pull chance, and the
reward rules in words. Long-run figures are exact unless the table says `long_run_rates: simulated`;
then they come from a Monte Carlo run seeded from the content hash, and the disclosure says so, with
the run's size, its seed and each rate's margin of error. An exact table whose pity chain could exceed
the state limit (`Disclosure.Options`) is refused with `StateLimitException`. The JSON and Markdown renderings are pinned by golden files in
`src/test/resources/golden`; after an intended change, rerun the tests with `-Dgolden.update=true`
and review the diff.
