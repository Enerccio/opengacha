package org.opengacha.engine;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.PoolId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.table.Branch;
import org.opengacha.engine.table.BranchId;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.FeaturedItem;
import org.opengacha.engine.table.Guarantee;
import org.opengacha.engine.table.OffRate;
import org.opengacha.engine.table.PityCurve;
import org.opengacha.engine.table.PityRule;
import org.opengacha.engine.table.Pool;
import org.opengacha.engine.table.PoolEntry;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;
import org.opengacha.engine.table.WeightedPool;

/** The example tables from design.md, built in code. Shared with the simulator's tests. */
public final class ReferenceTables {

    public static final CategoryId CHARACTER = new CategoryId("character");
    public static final CategoryId WEAPON = new CategoryId("weapon");

    public static final Pool STANDARD_5 = pool("pool_standard_5", CHARACTER, "char_a", "char_b", "char_c", "char_d",
            "char_e", "char_f", "char_g");
    public static final Pool STANDARD_4 = new Pool(new PoolId("pool_standard_4"), List.of(
            PoolEntry.of(item("char_x"), CHARACTER),
            PoolEntry.of(item("char_y"), CHARACTER),
            PoolEntry.of(item("char_m"), CHARACTER),
            PoolEntry.of(item("char_n"), CHARACTER),
            PoolEntry.of(item("wpn_4a"), WEAPON),
            PoolEntry.of(item("wpn_4b"), WEAPON)));
    public static final Pool WEAPONS_3 = pool("pool_weapons_3", WEAPON, "wpn_3a", "wpn_3b", "wpn_3c", "wpn_3d", "wpn_3e");
    public static final Pool STANDARD_WEAPON_5 = pool("pool_standard_weapon_5", WEAPON, "wpn_s1", "wpn_s2", "wpn_s3",
            "wpn_s4", "wpn_s5");
    public static final Pool WEAPON_4 = pool("pool_weapon_4", WEAPON, "wpn_4a", "wpn_4b", "wpn_4c");
    public static final Pool STANDARD_5_FULL = pool("pool_standard_5_full", CHARACTER, "char_aria", "char_a", "char_b",
            "char_c", "char_d", "char_e", "char_f", "char_g", "char_h");
    public static final Pool WINTER_RERUN_5 = pool("pool_winter_rerun_5", CHARACTER, "char_w1", "char_w2", "char_h");

    public static final ItemId ARIA = item("char_aria");
    public static final ItemId BREN = item("char_bren");
    public static final ItemId HALBERD = item("wpn_halberd");
    public static final ItemId BOW = item("wpn_bow");

    private ReferenceTables() {}

    /** §7.1: 0.6 % with soft pity from 74 and hard pity at 90, 50/50 with a guarantee. */
    public static RateTable limitedCharacter() {
        return table("limited_char", Set.of(c("since_5"), c("since_4"), c("lost_5050"), c("lost_4_5050"), c("fate_points")),
                new Tier(5, TierBase.fixed(6_000),
                        new PityRule(c("since_5"), 90, new PityCurve.Linear(74, new Ppm(60_000))),
                        Set.of(c("since_5"), c("since_4")),
                        new Distribution.RateUp(new Ppm(500_000), new Guarantee(c("lost_5050"), 1),
                                List.of(FeaturedItem.of(ARIA, CHARACTER)), OffRate.of(STANDARD_5))),
                new Tier(4, TierBase.fixed(51_000), PityRule.hard(c("since_4"), 10), Set.of(c("since_4")),
                        new Distribution.RateUp(new Ppm(500_000), new Guarantee(c("lost_4_5050"), 1),
                                featured(CHARACTER, "char_x", "char_y", "char_z"), OffRate.of(STANDARD_4))),
                Tier.remainder(3, Distribution.uniform(WEAPONS_3)));
    }

    /** §7.2: weapon banner, hard pity 80, 75/25, the player targets one of two featured weapons. */
    public static RateTable limitedWeapon() {
        return table("limited_weapon", Set.of(c("w_since_5"), c("w_since_4"), c("w_lost_5"), c("w_fate")),
                new Tier(5, TierBase.fixed(7_000),
                        new PityRule(c("w_since_5"), 80, new PityCurve.Linear(63, new Ppm(70_000))),
                        Set.of(c("w_since_5"), c("w_since_4")),
                        new Distribution.Targeted(
                                new Distribution.RateUp(new Ppm(750_000), new Guarantee(c("w_lost_5"), 1),
                                        featured(WEAPON, "wpn_halberd", "wpn_bow"), OffRate.of(STANDARD_WEAPON_5)),
                                c("w_fate"), 1)),
                new Tier(4, TierBase.fixed(60_000), PityRule.hard(c("w_since_4"), 10), Set.of(c("w_since_4")),
                        Distribution.uniform(WEAPON_4)),
                Tier.remainder(3, Distribution.uniform(WEAPONS_3)));
    }

    /** §8.4: spark model, flat rates without pity or guarantee. */
    public static RateTable spark() {
        return table("limited_spark", Set.of(),
                new Tier(5, TierBase.fixed(40_000), null, Set.of(),
                        new Distribution.RateUp(new Ppm(500_000), null,
                                List.of(FeaturedItem.of(ARIA, CHARACTER)), OffRate.of(STANDARD_5))),
                new Tier(4, TierBase.fixed(430_000), null, Set.of(), Distribution.uniform(STANDARD_4)),
                Tier.remainder(3, Distribution.uniform(WEAPONS_3)));
    }

    /** §7.2: standard banner, the 5★ tier splits into characters and weapons with catch-up after 2. */
    public static RateTable standardSplit() {
        return table("standard", Set.of(c("std_since_5"), c("std_since_4"), c("std_no_char_5"), c("std_no_wpn_5")),
                new Tier(5, TierBase.fixed(6_000),
                        new PityRule(c("std_since_5"), 90, new PityCurve.Linear(74, new Ppm(60_000))),
                        Set.of(c("std_since_5"), c("std_since_4")),
                        Distribution.Split.of(
                                new Branch(new BranchId("character"), new Ppm(500_000),
                                        new Guarantee(c("std_no_char_5"), 2), Distribution.uniform(STANDARD_5)),
                                new Branch(new BranchId("weapon"), new Ppm(500_000),
                                        new Guarantee(c("std_no_wpn_5"), 2), Distribution.uniform(STANDARD_WEAPON_5)))),
                new Tier(4, TierBase.fixed(51_000), PityRule.hard(c("std_since_4"), 10), Set.of(c("std_since_4")),
                        Distribution.uniform(STANDARD_4)),
                Tier.remainder(3, Distribution.uniform(WEAPONS_3)));
    }

    /** §7.4/§7.5: two featured characters; off-rate from the standard pool (3) and a rerun pool (1). */
    public static RateTable multiFeatured() {
        return table("limited_duo", Set.of(c("since_5"), c("since_4"), c("lost_5050"), c("lost_4_5050")),
                new Tier(5, TierBase.fixed(6_000),
                        new PityRule(c("since_5"), 90, new PityCurve.Linear(74, new Ppm(60_000))),
                        Set.of(c("since_5"), c("since_4")),
                        new Distribution.RateUp(new Ppm(500_000), new Guarantee(c("lost_5050"), 1),
                                featured(CHARACTER, "char_aria", "char_bren"),
                                new OffRate(List.of(new WeightedPool(STANDARD_5_FULL, 3), WeightedPool.of(WINTER_RERUN_5)),
                                        true))),
                new Tier(4, TierBase.fixed(51_000), PityRule.hard(c("since_4"), 10), Set.of(c("since_4")),
                        new Distribution.RateUp(new Ppm(500_000), new Guarantee(c("lost_4_5050"), 1),
                                featured(CHARACTER, "char_x", "char_y", "char_z"), OffRate.of(STANDARD_4))),
                Tier.remainder(3, Distribution.uniform(WEAPONS_3)));
    }

    public static List<RateTable> all() {
        return List.of(limitedCharacter(), limitedWeapon(), spark(), standardSplit(), multiFeatured());
    }

    public static RateTable table(String id, Set<CounterKey> counters, Tier... tiers) {
        return new RateTable(new RateTableId(id), 1, new PityPoolId(id), counters, List.of(tiers));
    }

    public static Pool pool(String id, CategoryId category, String... items) {
        return new Pool(new PoolId(id), Arrays.stream(items).map(i -> PoolEntry.of(item(i), category)).toList());
    }

    public static List<FeaturedItem> featured(CategoryId category, String... items) {
        return Arrays.stream(items).map(i -> FeaturedItem.of(item(i), category)).toList();
    }

    public static ItemId item(String id) {
        return new ItemId(id);
    }

    public static CounterKey c(String key) {
        return new CounterKey(key);
    }

    public static PityState state(Object... keysAndValues) {
        PityState state = PityState.EMPTY;
        for (int i = 0; i < keysAndValues.length; i += 2) {
            state = state.with(c((String) keysAndValues[i]), (Integer) keysAndValues[i + 1]);
        }
        return state;
    }
}
