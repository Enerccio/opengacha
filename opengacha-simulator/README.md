# opengacha-simulator

Effective rates for a banner: what players actually get in the long run, once pity, guarantees, reward rules and secondary rolls are taken into account. Two independent tools, which the tests check against each other:

- **`ExactAnalysis`** builds a Markov chain over the pity counters from the engine's exact per-pull odds and solves it.
- **`MonteCarlo`** simulates many players pulling through the real engine, reward rules and secondary rolls.

## Exact analysis

```java
PullSetup setup = new PullSetup(banner, rateTable, rewardRules, itemCatalog);
List<Funding> paid = List.of(Funding.of("premium_paid", 160));

ExactAnalysis analysis = ExactAnalysis.of(setup, paid, null);   // null: no chosen target
analysis.tierRate(5);              // long-run share of pulls that are 5★
analysis.featuredShare(5);         // of those, the share that is featured
analysis.itemRates();              // every item's long-run share of pulls
analysis.currencyPerPull();        // expected reward-rule currency per pull, secondary rolls included
analysis.secondaryRates();         // per secondary table: trigger rate and item chances per main pull
analysis.pullsTo(r -> r.rarity() == 5 && r.featured());   // expected, median, p90, p99, worst case
```

For the reference table of design.md §7.1 (0.6 %, soft pity from 74 by 6 %, hard pity at 90, 50/50 with a guarantee after one loss):

| Figure | Value |
|---|---|
| Consolidated 5★ rate | 1.6052 % (1 in 62.30 pulls) |
| Featured share of 5★ results | 2/3 |
| Expected pulls to the featured 5★ | 93.45 |
| Worst case | 180 pulls |

How it works:

- **States.** A pity state is the set of counters the table reads. A counter beyond the point where the table stops telling values apart (hard pity, a curve at 100 %, a due guarantee) is clamped there, so the chain is finite: at most 90 × 10 × 2 × 2 states for the table above.
- **Long-run rates** come from the stationary distribution, found by power iteration on the lazy chain `(I + P) / 2` to about 1e-12. Every per-pull probability is the engine's exact fraction.
- **Pulls to a goal** propagate the distribution from a fresh state until almost no mass is left. The worst case is found exactly, by tracking which states can still be reached without the goal; if that set cycles, there is no worst case (a flat-rate banner).
- **Rewards** apply the reward rules to every possible roll, weighted by how often it happens. Rules depend on funding (spark only for premium, say), so the analysis takes the funding of a pull as input.
- **Secondary rolls** use their own table's chain, which only moves when they are triggered. This is exact unless a secondary table shares a pity pool with its parent; Monte Carlo covers that case.

### State limit

A chain costs memory in proportion to its states, and their number is the product of every counter's range, so it grows fast. `StateBound.of(table)` computes that product from the table alone, without building anything. `ExactAnalysis.of(setup, funding, target, maxStates)` checks it first (for the banner's table and every secondary table) and throws `StateLimitException` before building a chain that could exceed the limit; the message names the counters that drive the bound. The default limit is `ExactAnalysis.DEFAULT_MAX_STATES` (250,000).

### Simulated analysis

For a table over the limit, `SimulatedAnalysis.of(setup, funding, players, pullsPerPlayer, seed)` gives the same figures from a Monte Carlo run: tier rates with their 95 % margin of error (measured across players, since pity links one player's pulls), pulls to a featured top-tier item, and secondary rolls. The horizon is raised to at least four worst cases. The worst case is not simulated: `featuredWorstCase(table)` proves it from hard pity and the guarantee, or reports none.

## Monte Carlo

```java
MonteCarloReport report = MonteCarlo.run(setup, paid, null, 250, 4_000, 2027L,
        r -> r.rarity() == 5 && r.featured());
report.tierRate(5);
report.currencyPerPull(new CurrencyId("spark_limited"));
report.meanPullsToGoal();
report.pullsToGoalPercentile(0.9);
```

Every player starts with empty pity and gets its own random sequence, derived from the seed and the player's index. Players run in parallel and their totals are summed, so the same seed always gives the same report.

Rates are what fresh players see over the chosen number of pulls. Over short horizons they read slightly below the long-run rates, because pity has not built up yet (for the table above, about 0.4 top-tier hits fewer per player). Use long horizons when comparing with the exact analysis.

## Not here yet

- Account profiles (new account, owns the featured unit, maxed) need item acquisition rules; they come with the inventory step.
- Spark reachability (a capped currency must be able to reach the shop price) is a publish-time check of the rate table configuration.
