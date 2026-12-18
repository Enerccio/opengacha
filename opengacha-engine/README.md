# opengacha-engine

The pure gacha roll engine. It takes a rate table, a player's pity counters and a random source, and returns what was rolled plus the new counters. It does no I/O, reads no clock and depends on nothing but `opengacha-common`, so the server, the simulator and the tests all run the same code. You can also use it as a plain library.

## Building a rate table

Rate tables will normally come from YAML (a later step). In code, a 0.6 % top tier with soft pity from pull 74, hard pity at 90 and a 50/50 with a guarantee looks like this:

```java
CounterKey since5 = new CounterKey("since_5"), since4 = new CounterKey("since_4");
CounterKey lost5050 = new CounterKey("lost_5050");
CategoryId character = new CategoryId("character");

Pool standard5 = Pool.of(new PoolId("pool_standard_5"),
        PoolEntry.of(new ItemId("char_a"), character),
        PoolEntry.of(new ItemId("char_b"), character));
Pool filler = Pool.of(new PoolId("pool_3"), PoolEntry.of(new ItemId("wpn_3a"), new CategoryId("weapon")));

RateTable table = new RateTable(
        new RateTableId("limited_char"), 1, new PityPoolId("limited_char"),
        Set.of(since5, since4, lost5050),
        List.of(
                new Tier(5, TierBase.fixed(6_000),
                        new PityRule(since5, 90, new PityCurve.Linear(74, new Ppm(60_000))),
                        Set.of(since5, since4),
                        new Distribution.RateUp(new Ppm(500_000), new Guarantee(lost5050, 1),
                                List.of(FeaturedItem.of(new ItemId("char_aria"), character)),
                                OffRate.of(standard5))),
                new Tier(4, TierBase.fixed(51_000), PityRule.hard(since4, 10), Set.of(since4),
                        Distribution.uniform(standard5)),
                Tier.remainder(3, Distribution.uniform(filler))));
```

An impossible table throws `InvalidRateTableException`, which lists every problem and where it is (`tier 5 > branch 'weapon': ...`).

## Pulling

```java
PullOutcome outcome = PullEngine.pull(table, state, randomSource);
outcome.result();   // rarity, item, category, featured, branch path, pool, pity trigger, guarantees used
outcome.state();    // the counters after the pull; store these

List<PullOutcome> ten = PullEngine.pullMany(table, state, randomSource, 10, null);
```

For a targeted distribution, pass the player's chosen item as the last argument of `pull`.

## Odds

```java
ProbabilityTable odds = Probabilities.base(table);                // no pity, no guarantee due
ProbabilityTable mine = Probabilities.current(table, state, null); // this player's next pull
odds.item(new ItemId("char_aria")).orElseThrow().probability();   // exact Fraction, e.g. 3/1000
```

The odds are computed by walking every possible choice through the same code as a random pull, so they can't disagree with actual rolls.

## Rules worth knowing

- **Rates are given out from the highest rarity down.** A tier never gets more than the higher tiers left. A tier at hard pity takes everything left ("this tier or better").
- **Thresholds use `>=`.** A counter above a lowered hard pity triggers it on the next pull.
- **Guarantees** count consecutive misses. Due guarantees force their outcome without a draw.
- **Targeted:** every result that is not the target adds a point; at the threshold, the next result of that tier is the target.
- **Randomness contract:** a choice between two or more candidates takes one `nextInt(total weight)`, in a fixed order; a choice with one candidate takes none. See the `PullEngine` Javadoc.

## Tests

`ScriptedRandom` (from `opengacha-testing`) scripts the exact draws for each rule; `SeededRandom` drives statistical tests that compare random pulls with the exact odds and with an independently calculated consolidated rate.
