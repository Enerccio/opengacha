package org.opengacha.config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.table.Branch;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;

/**
 * What changes for players when a banner moves from one rate table version to another (design
 * §9.3). Players keep their counters, so anything that lowers a rate on some pull, raises a
 * threshold, or stops a counter from carrying over is unfavourable and needs confirmation.
 */
public record PityDiff(List<PityChange> changes) {

    public PityDiff {
        changes = List.copyOf(changes);
    }

    public static PityDiff compare(RateTable before, RateTable after) {
        List<PityChange> changes = new ArrayList<>();
        if (!before.pityPool().equals(after.pityPool())) {
            changes.add(new PityChange(Impact.UNFAVOURABLE, "pity pool", "changes from " + before.pityPool() + " to "
                    + after.pityPool() + "; counters do not carry over"));
        }
        for (CounterKey counter : before.counters().stream().sorted(java.util.Comparator.comparing(CounterKey::value)).toList()) {
            if (!after.counters().contains(counter)) {
                changes.add(new PityChange(Impact.UNFAVOURABLE, "counter " + counter, "is removed; players lose its progress"));
            }
        }
        for (CounterKey counter : after.counters().stream().sorted(java.util.Comparator.comparing(CounterKey::value)).toList()) {
            if (!before.counters().contains(counter)) {
                changes.add(new PityChange(Impact.NEUTRAL, "counter " + counter, "is added"));
            }
        }
        Map<Integer, Tier> afterTiers = new LinkedHashMap<>();
        after.tiers().forEach(tier -> afterTiers.put(tier.rarity(), tier));
        for (Tier old : before.tiers()) {
            Tier updated = afterTiers.remove(old.rarity());
            if (updated == null) {
                changes.add(new PityChange(Impact.UNFAVOURABLE, "tier " + old.rarity(), "is removed"));
            } else {
                tier(old, updated, changes);
            }
        }
        afterTiers.values().forEach(tier -> changes.add(new PityChange(Impact.NEUTRAL, "tier " + tier.rarity(), "is added")));
        return new PityDiff(changes);
    }

    /** True if any change is unfavourable to players. */
    public boolean requiresConfirmation() {
        return changes.stream().anyMatch(change -> change.impact() == Impact.UNFAVOURABLE);
    }

    public List<PityChange> unfavourable() {
        return changes.stream().filter(change -> change.impact() == Impact.UNFAVOURABLE).toList();
    }

    private static void tier(Tier before, Tier after, List<PityChange> changes) {
        String where = "tier " + before.rarity();
        PityRule oldPity = before.pity();
        PityRule newPity = after.pity();
        if (oldPity != null && newPity != null && !oldPity.counter().equals(newPity.counter())) {
            changes.add(new PityChange(Impact.UNFAVOURABLE, where, "pity counter changes from " + oldPity.counter()
                    + " to " + newPity.counter() + "; progress does not carry over"));
        }
        if (before.base() instanceof TierBase.Fixed(Ppm oldBase) && after.base() instanceof TierBase.Fixed(Ppm newBase)) {
            rates(where, oldBase, oldPity, newBase, newPity, changes);
        } else if (before.isRemainder() != after.isRemainder()) {
            changes.add(new PityChange(Impact.UNFAVOURABLE, where, "switches between a fixed rate and the remainder"));
        }
        Set<CounterKey> addedResets = new HashSet<>(after.resets());
        addedResets.removeAll(before.resets());
        Set<CounterKey> removedResets = new HashSet<>(before.resets());
        removedResets.removeAll(after.resets());
        if (!addedResets.isEmpty()) {
            changes.add(new PityChange(Impact.UNFAVOURABLE, where, "a hit now also resets " + sorted(addedResets)));
        }
        if (!removedResets.isEmpty()) {
            changes.add(new PityChange(Impact.FAVOURABLE, where, "a hit no longer resets " + sorted(removedResets)));
        }
        distribution(where, before.distribution(), after.distribution(), changes);
    }

    /** Compares the tier's rate on every pull number up to the later hard pity. */
    private static void rates(String where, Ppm oldBase, @Nullable PityRule oldPity, Ppm newBase, @Nullable PityRule newPity,
            List<PityChange> changes) {
        int horizon = Math.max(horizon(oldPity), horizon(newPity));
        int better = 0;
        int worse = 0;
        for (int pull = 1; pull <= horizon; pull++) {
            int difference = Integer.compare(rate(newBase, newPity, pull), rate(oldBase, oldPity, pull));
            if (difference > 0) {
                better++;
            } else if (difference < 0) {
                worse++;
            }
        }
        if (better == 0 && worse == 0) {
            return;
        }
        String summary = describe(oldBase, oldPity) + " → " + describe(newBase, newPity);
        if (worse == 0) {
            changes.add(new PityChange(Impact.FAVOURABLE, where, "higher or equal rate on every pull: " + summary));
        } else if (better == 0) {
            changes.add(new PityChange(Impact.UNFAVOURABLE, where, "lower rate on " + worse + " pull(s): " + summary));
        } else {
            changes.add(new PityChange(Impact.UNFAVOURABLE, where,
                    "higher rate on " + better + " pull(s) but lower on " + worse + ": " + summary));
        }
    }

    private static int horizon(@Nullable PityRule pity) {
        if (pity == null) {
            return 1;
        }
        return pity.hard() != null ? pity.hard() : 10_000;
    }

    private static int rate(Ppm base, @Nullable PityRule pity, int pull) {
        if (pity == null) {
            return base.value();
        }
        if (pity.hard() != null && pull >= pity.hard()) {
            return Ppm.SCALE;
        }
        return pity.curve().rate(base, pull).value();
    }

    private static String describe(Ppm base, @Nullable PityRule pity) {
        String text = "base " + base.value() + " ppm";
        if (pity != null) {
            text += ", " + pity.curve().getClass().getSimpleName().toLowerCase() + " curve";
            if (pity.hard() != null) {
                text += ", hard pity " + pity.hard();
            }
        }
        return text;
    }

    private record GuaranteeSpec(CounterKey counter, int threshold) {}

    private static void distribution(String where, Distribution before, Distribution after, List<PityChange> changes) {
        Map<String, GuaranteeSpec> oldGuarantees = new LinkedHashMap<>();
        Map<String, GuaranteeSpec> newGuarantees = new LinkedHashMap<>();
        guarantees(before, where, oldGuarantees);
        guarantees(after, where, newGuarantees);
        oldGuarantees.forEach((key, old) -> {
            GuaranteeSpec updated = newGuarantees.get(key);
            if (updated == null) {
                changes.add(new PityChange(Impact.UNFAVOURABLE, key, "is removed"));
            } else if (!old.counter().equals(updated.counter())) {
                changes.add(new PityChange(Impact.UNFAVOURABLE, key, "counter changes from " + old.counter() + " to "
                        + updated.counter() + "; progress does not carry over"));
            } else if (updated.threshold() > old.threshold()) {
                changes.add(new PityChange(Impact.UNFAVOURABLE, key, "needs " + updated.threshold() + " instead of " + old.threshold()));
            } else if (updated.threshold() < old.threshold()) {
                changes.add(new PityChange(Impact.FAVOURABLE, key, "needs " + updated.threshold() + " instead of " + old.threshold()));
            }
        });
        newGuarantees.forEach((key, added) -> {
            if (!oldGuarantees.containsKey(key)) {
                changes.add(new PityChange(Impact.FAVOURABLE, key, "is added (" + added.counter() + ", " + added.threshold() + ")"));
            }
        });

        Distribution.RateUp oldRateUp = rateUp(before);
        Distribution.RateUp newRateUp = rateUp(after);
        if (oldRateUp != null && newRateUp != null) {
            int compared = newRateUp.featuredShare().compareTo(oldRateUp.featuredShare());
            if (compared != 0) {
                changes.add(new PityChange(compared > 0 ? Impact.FAVOURABLE : Impact.UNFAVOURABLE, where,
                        "featured share changes from " + oldRateUp.featuredShare().value() + " ppm to " + newRateUp.featuredShare().value() + " ppm"));
            }
            if (!oldRateUp.featuredItems().equals(newRateUp.featuredItems())) {
                changes.add(new PityChange(Impact.NEUTRAL, where, "featured items change from "
                        + oldRateUp.featuredItems() + " to " + newRateUp.featuredItems()));
            }
        } else if ((oldRateUp == null) != (newRateUp == null)) {
            changes.add(new PityChange(Impact.UNFAVOURABLE, where, "switches between a rate-up and another strategy"));
        }
        Set<ItemId> oldItems = ConfigLoader.itemsOf(before);
        Set<ItemId> newItems = ConfigLoader.itemsOf(after);
        if (!oldItems.equals(newItems)) {
            Set<ItemId> added = new HashSet<>(newItems);
            added.removeAll(oldItems);
            Set<ItemId> removed = new HashSet<>(oldItems);
            removed.removeAll(newItems);
            changes.add(new PityChange(Impact.NEUTRAL, where, "items added " + sortedItems(added) + ", removed " + sortedItems(removed)));
        }
    }

    private static void guarantees(Distribution distribution, String where, Map<String, GuaranteeSpec> out) {
        switch (distribution) {
            case Distribution.Uniform uniform -> {}
            case Distribution.RateUp rateUp -> {
                if (rateUp.guarantee() != null) {
                    out.put(where + " rate-up guarantee", new GuaranteeSpec(rateUp.guarantee().counter(), rateUp.guarantee().afterLosses()));
                }
            }
            case Distribution.Targeted targeted -> {
                out.put(where + " target points", new GuaranteeSpec(targeted.points(), targeted.pointsToGuarantee()));
                guarantees(targeted.inner(), where, out);
            }
            case Distribution.Split split -> {
                for (Branch branch : split.branches()) {
                    String branchWhere = where + " > branch '" + branch.id() + "'";
                    if (branch.guarantee() != null) {
                        out.put(branchWhere + " guarantee",
                                new GuaranteeSpec(branch.guarantee().counter(), branch.guarantee().afterLosses()));
                    }
                    guarantees(branch.then(), branchWhere, out);
                }
            }
        }
    }

    private static Distribution.@Nullable RateUp rateUp(Distribution distribution) {
        return switch (distribution) {
            case Distribution.RateUp rateUp -> rateUp;
            case Distribution.Targeted targeted -> targeted.inner();
            default -> null;
        };
    }

    private static List<String> sorted(Set<CounterKey> counters) {
        return counters.stream().map(CounterKey::value).sorted().toList();
    }

    private static List<String> sortedItems(Set<ItemId> items) {
        return items.stream().map(ItemId::value).sorted().toList();
    }
}
