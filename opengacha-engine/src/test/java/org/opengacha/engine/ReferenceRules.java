package org.opengacha.engine;

import java.util.Set;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.Tag;
import org.opengacha.engine.event.BannerContext;
import org.opengacha.engine.rules.Action;
import org.opengacha.engine.rules.Condition;
import org.opengacha.engine.rules.ItemCatalog;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.rules.Rule;
import org.opengacha.engine.rules.RuleGroup;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.Pool;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;

/** The example reward rules from design.md §6.6 and §8.3, built in code. Shared with the simulator's tests. */
public final class ReferenceRules {

    public static final CategoryId COSMETIC = new CategoryId("cosmetic");
    public static final Pool COSMETICS = ReferenceTables.pool("pool_cosmetics", COSMETIC, "cos_a", "cos_b", "cos_c");
    public static final Pool NOTHING = ReferenceTables.pool("pool_nothing", new CategoryId("nothing"), "nothing");
    public static final BannerContext LIMITED_BANNER =
            new BannerContext(new BannerId("limited_aria_2027_01"), Set.of(new Tag("limited"), new Tag("character")));
    public static final ItemCatalog CATALOG = ItemCatalog.of(java.util.Map.of(
            ReferenceTables.ARIA, Set.of(new Tag("limited"), new Tag("fire"))));

    private ReferenceRules() {}

    /** §6.6: a free 2 % chance at a cosmetic; a hit grants a cosmetic token through its own rules. */
    public static RateTable cosmeticRoll() {
        return ReferenceTables.table("cosmetic_roll", Set.of(),
                new Tier(1, TierBase.fixed(20_000), null, Set.of(), Distribution.uniform(COSMETICS)),
                Tier.remainder(0, Distribution.uniform(NOTHING)));
    }

    public static RewardRuleSet cosmeticRules() {
        return RewardRuleSet.of("cosmetic_rewards", 1,
                RuleGroup.first("token", Rule.of(Condition.Rarity.exactly(1), Action.GrantCurrency.of("cosmetic_token", 1))));
    }

    /**
     * §8.3 and §6.6: spark points for pulls paid with premium or limited tickets, currency by
     * rarity, and a consolation roll when the main roll misses the top tier.
     */
    public static RewardRuleSet standardPullRewards() {
        return RewardRuleSet.of("std_pull_rewards", 3,
                RuleGroup.all("spark",
                        Rule.of(Condition.FundedBy.anyOf("premium_paid", "premium_free", "ticket_limited"),
                                Action.GrantCurrency.of("spark_limited", 1))),
                RuleGroup.first("rarity_value",
                        Rule.of(Condition.Rarity.exactly(5), Action.GrantCurrency.of("exchange_star", 10)),
                        Rule.of(Condition.Rarity.exactly(4), Action.GrantCurrency.of("exchange_star", 2)),
                        Rule.of(Condition.Rarity.exactly(3), Action.GrantCurrency.of("exchange_dust", 15))),
                RuleGroup.first("consolation",
                        Rule.of(new Condition.Not(Condition.Rarity.exactly(5)),
                                new Action.Roll(cosmeticRoll(), cosmeticRules()))));
    }

    public static PullSetup limitedSetup() {
        return new PullSetup(LIMITED_BANNER, ReferenceTables.limitedCharacter(), standardPullRewards(), CATALOG);
    }
}
