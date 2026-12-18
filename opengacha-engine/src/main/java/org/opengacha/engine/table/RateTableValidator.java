package org.opengacha.engine.table;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.common.value.Ppm;

/** The checks that span several parts of a rate table. Collects every problem before failing. */
final class RateTableValidator {

    private final Set<CounterKey> declared;
    private final List<String> problems = new ArrayList<>();
    private final Map<CounterKey, String> roles = new HashMap<>();

    private RateTableValidator(Set<CounterKey> declared) {
        this.declared = declared;
    }

    /** @param tiers ordered from the highest rarity down */
    static void validate(RateTableId id, Set<CounterKey> counters, List<Tier> tiers) {
        RateTableValidator validator = new RateTableValidator(counters);
        validator.tiers(tiers);
        if (!validator.problems.isEmpty()) {
            throw new InvalidRateTableException(id, validator.problems);
        }
    }

    private void tiers(List<Tier> tiers) {
        if (tiers.isEmpty()) {
            problems.add("it has no tiers");
            return;
        }
        Set<Integer> rarities = new HashSet<>();
        for (Tier tier : tiers) {
            if (!rarities.add(tier.rarity())) {
                problems.add("tier " + tier.rarity() + " is defined more than once");
            }
        }
        List<Tier> remainders = tiers.stream().filter(Tier::isRemainder).toList();
        if (remainders.size() != 1) {
            problems.add("exactly one tier must have base 'remainder', found " + remainders.size());
        } else if (remainders.getFirst() != tiers.getLast()) {
            problems.add("the remainder tier must be the lowest rarity, but tier " + tiers.getLast().rarity()
                    + " is below tier " + remainders.getFirst().rarity());
        }
        long fixed = 0;
        for (Tier tier : tiers) {
            if (tier.base() instanceof TierBase.Fixed(Ppm rate)) {
                fixed += rate.value();
            }
        }
        if (fixed > Ppm.SCALE) {
            problems.add("the fixed base rates add up to " + fixed + " ppm, more than 1,000,000");
        }
        for (Tier tier : tiers) {
            tier(tier);
        }
    }

    private void tier(Tier tier) {
        String where = "tier " + tier.rarity();
        PityRule pity = tier.pity();
        if (pity != null) {
            if (tier.base() instanceof TierBase.Fixed(Ppm base)) {
                pity(where, base, pity);
            } else {
                problems.add(where + ": the remainder tier cannot have pity");
            }
        }
        for (CounterKey reset : tier.resets()) {
            if (!declared.contains(reset)) {
                problems.add(where + ": resets counter '" + reset + "', which the pity pool does not declare");
            }
        }
        distribution(where, tier.distribution());
    }

    private void pity(String where, Ppm base, PityRule pity) {
        counter(where, pity.counter(), "the pity counter of " + where);
        Integer hard = pity.hard();
        switch (pity.curve()) {
            case PityCurve.None none -> {
                if (hard == null) {
                    problems.add(where + ": pity has neither soft nor hard pity, so it does nothing");
                }
            }
            case PityCurve.Linear linear -> {
                if (hard != null && linear.start() >= hard) {
                    problems.add(where + ": soft pity starts at pull " + linear.start()
                            + ", which is not before hard pity at pull " + hard);
                }
            }
            case PityCurve.Table table -> {
                if (hard != null && table.rates().lastKey() >= hard) {
                    problems.add(where + ": the pity table must end before hard pity at pull " + hard
                            + ", but has an entry for pull " + table.rates().lastKey());
                }
                Ppm previous = base;
                String previousLabel = "the base rate";
                for (Map.Entry<Integer, Ppm> entry : table.rates().entrySet()) {
                    if (entry.getValue().compareTo(previous) < 0) {
                        problems.add(where + ": the pity table rate at pull " + entry.getKey() + " ("
                                + entry.getValue() + ") is lower than " + previousLabel + " (" + previous + ")");
                    }
                    previous = entry.getValue();
                    previousLabel = "at pull " + entry.getKey();
                }
            }
        }
    }

    private void distribution(String where, Distribution distribution) {
        switch (distribution) {
            case Distribution.Uniform uniform -> {}
            case Distribution.Split split -> split(where, split);
            case Distribution.RateUp rateUp -> rateUp(where, rateUp);
            case Distribution.Targeted targeted -> {
                counter(where, targeted.points(), "the target points counter of " + where);
                rateUp(where, targeted.inner());
            }
        }
    }

    private void split(String where, Distribution.Split split) {
        List<Branch> branches = split.branches();
        if (branches.size() < 2) {
            problems.add(where + ": a split needs at least two branches");
        }
        Set<BranchId> ids = new HashSet<>();
        long shares = 0;
        List<String> guaranteed = new ArrayList<>();
        for (Branch branch : branches) {
            if (!ids.add(branch.id())) {
                problems.add(where + ": branch '" + branch.id() + "' is defined more than once");
            }
            shares += branch.share().value();
            if (branch.guarantee() != null) {
                guaranteed.add("'" + branch.id() + "'");
            }
        }
        if (shares != Ppm.SCALE) {
            problems.add(where + ": the branch shares add up to " + shares + " ppm, not 1,000,000");
        }
        // With two branches, a hit on one resets its counter, so only one guarantee is ever due.
        // With a third branch, it can raise two counters at once.
        if (guaranteed.size() >= 2 && branches.size() >= 3 && !split.prioritized()) {
            problems.add(where + ": the guarantees of branches " + String.join(", ", guaranteed)
                    + " can be due at the same time; mark the split as prioritized to let the first listed win");
        }
        for (Branch branch : branches) {
            String branchWhere = where + " > branch '" + branch.id() + "'";
            Guarantee guarantee = branch.guarantee();
            if (guarantee != null) {
                counter(branchWhere, guarantee.counter(), "the guarantee counter of " + branchWhere);
            }
            distribution(branchWhere, branch.then());
        }
    }

    private void rateUp(String where, Distribution.RateUp rateUp) {
        Set<ItemId> featured = new HashSet<>();
        for (FeaturedItem item : rateUp.featured()) {
            if (!featured.add(item.item())) {
                problems.add(where + ": featured item " + item.item() + " is listed more than once");
            }
        }
        OffRate offRate = rateUp.offRate();
        if (rateUp.featuredShare().isCertain()) {
            if (offRate != null) {
                problems.add(where + ": the featured share is 100 %, so the off-rate pools would never be used");
            }
            if (rateUp.guarantee() != null) {
                problems.add(where + ": the featured share is 100 %, so the guarantee could never trigger");
            }
        } else if (offRate == null) {
            problems.add(where + ": the featured share is below 100 %, so off-rate pools are required");
        } else if (offRate.excludeFeatured()) {
            for (WeightedPool pool : offRate.pools()) {
                if (pool.pool().without(featured).isEmpty()) {
                    problems.add(where + ": off-rate pool '" + pool.pool().id()
                            + "' has only featured items, so nothing is left after excluding them");
                }
            }
        }
        Guarantee guarantee = rateUp.guarantee();
        if (guarantee != null) {
            counter(where, guarantee.counter(), "the guarantee counter of " + where);
        }
    }

    private void counter(String where, CounterKey key, String role) {
        if (!declared.contains(key)) {
            problems.add(where + ": uses counter '" + key + "', which the pity pool does not declare");
        }
        String existing = roles.putIfAbsent(key, role);
        if (existing != null) {
            problems.add(where + ": counter '" + key + "' is already " + existing
                    + "; each counter can have only one role");
        }
    }
}
