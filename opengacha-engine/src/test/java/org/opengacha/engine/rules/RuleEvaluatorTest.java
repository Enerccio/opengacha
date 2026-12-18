package org.opengacha.engine.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.opengacha.engine.ReferenceTables.ARIA;
import static org.opengacha.engine.ReferenceTables.CHARACTER;
import static org.opengacha.engine.ReferenceTables.WEAPON;
import static org.opengacha.engine.ReferenceTables.c;
import static org.opengacha.engine.ReferenceTables.item;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.common.id.RuleSetId;
import org.opengacha.common.id.Tag;
import org.opengacha.common.value.Amount;
import org.opengacha.engine.PityTrigger;
import org.opengacha.engine.ReferenceRules;
import org.opengacha.engine.RollResult;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.event.PullEvent;
import org.opengacha.engine.event.RollKind;

/** Plan 3.2: conditions, match modes and grants. */
class RuleEvaluatorTest {

    private static final Funding PAID = Funding.of("premium_paid", 160);
    private static final Funding EVENT_TICKET = Funding.of("ticket_event", 1);

    @Test
    void sparkIsGrantedForPremiumAndLimitedTicketsButNotEventTickets() {
        RewardRuleSet rules = ReferenceRules.standardPullRewards();

        assertThat(currencies(rules, event(3, "wpn_3a", WEAPON).funded(PAID).build())).contains("spark_limited:1");
        assertThat(currencies(rules, event(3, "wpn_3a", WEAPON).funded(Funding.of("ticket_limited", 1)).build()))
                .contains("spark_limited:1");
        assertThat(currencies(rules, event(3, "wpn_3a", WEAPON).funded(EVENT_TICKET).build()))
                .doesNotContain("spark_limited:1");
        assertThat(currencies(rules, event(3, "wpn_3a", WEAPON).funded(EVENT_TICKET, PAID).build()))
                .as("any_of: part of the cost was premium").contains("spark_limited:1");
    }

    @Test
    void firstMatchWinsInAFirstGroup() {
        RewardRuleSet rules = ReferenceRules.standardPullRewards();

        assertThat(currencies(rules, event(5, "char_aria", CHARACTER).build())).containsExactly("exchange_star:10");
        assertThat(currencies(rules, event(4, "char_x", CHARACTER).build())).containsExactly("exchange_star:2");
        assertThat(currencies(rules, event(3, "wpn_3a", WEAPON).build())).containsExactly("exchange_dust:15");
    }

    @Test
    void everyMatchFiresInAnAllGroupAndGrantsNameTheirRule() {
        RewardRuleSet rules = RewardRuleSet.of("multi", 2, RuleGroup.all("bonus",
                Rule.of(Condition.Rarity.atLeast(4), Action.GrantCurrency.of("gold", 5)),
                Rule.of(new Condition.Featured(), Action.GrantCurrency.of("gold", 7), new Action.GrantItem(item("ticket"), 2))));

        Evaluation evaluation = RuleEvaluator.evaluate(rules, event(5, "char_aria", CHARACTER).featured().build(), ItemCatalog.NONE);

        assertThat(evaluation.grants()).containsExactly(
                new Grant.CurrencyGrant(new CurrencyId("gold"), new Amount(5), new RuleRef(new RuleSetId("multi"), 2, "bonus", 0)),
                new Grant.CurrencyGrant(new CurrencyId("gold"), new Amount(7), new RuleRef(new RuleSetId("multi"), 2, "bonus", 1)),
                new Grant.ItemGrant(item("ticket"), 2, new RuleRef(new RuleSetId("multi"), 2, "bonus", 1)));
        assertThat(evaluation.rolls()).isEmpty();
    }

    @Test
    void rollActionsAskForSecondaryRolls() {
        Evaluation evaluation = RuleEvaluator.evaluate(
                ReferenceRules.standardPullRewards(), event(4, "char_x", CHARACTER).build(), ItemCatalog.NONE);

        assertThat(evaluation.rolls()).singleElement().satisfies(roll -> {
            assertThat(roll.roll().table().id()).isEqualTo(new RateTableId("cosmetic_roll"));
            assertThat(roll.source().group()).isEqualTo("consolation");
        });
        assertThat(RuleEvaluator.evaluate(ReferenceRules.standardPullRewards(), event(5, "char_aria", CHARACTER).build(),
                ItemCatalog.NONE).rolls()).isEmpty();
    }

    @Test
    void conditions() {
        PullEvent aria = event(5, "char_aria", CHARACTER).featured().pity(PityTrigger.SOFT).guarantee(c("lost_5050")).build();
        PullEvent weapon = event(3, "wpn_3a", WEAPON).build();
        ItemCatalog catalog = ReferenceRules.CATALOG;

        assertMatches(new Condition.BannerTag(new Tag("limited")), aria, weapon);
        assertThat(new Condition.BannerTag(new Tag("standard")).test(aria, catalog)).isFalse();
        assertMatches(new Condition.Category(CHARACTER), aria);
        assertMatches(new Condition.Item(ARIA), aria);
        assertMatches(new Condition.ItemTag(new Tag("fire")), aria);
        assertMatches(new Condition.Featured(), aria);
        assertMatches(new Condition.PityTriggered(Set.of(PityTrigger.SOFT, PityTrigger.HARD)), aria);
        assertMatches(new Condition.GuaranteeUsed(), aria);
        assertMatches(Condition.Rarity.atLeast(4), aria);
        assertMatches(new Condition.Rarity(3, 4), weapon);
        assertMatches(new Condition.Not(new Condition.Featured()), weapon);
        assertMatches(Condition.Any.of(new Condition.Item(ARIA), new Condition.Category(WEAPON)), aria, weapon);
        assertMatches(Condition.All.of(new Condition.Featured(), Condition.Rarity.exactly(5)), aria);
        assertMatches(Condition.always(), aria, weapon);
    }

    @Test
    void fundingConditions() {
        PullEvent paid = event(3, "wpn_3a", WEAPON).funded(PAID).build();
        PullEvent mixed = event(3, "wpn_3a", WEAPON).funded(PAID, EVENT_TICKET).build();
        PullEvent free = event(3, "wpn_3a", WEAPON).build();
        ItemCatalog none = ItemCatalog.NONE;

        Condition premiumOnly = Condition.FundedBy.allOf("premium_paid", "premium_free");
        assertThat(premiumOnly.test(paid, none)).isTrue();
        assertThat(premiumOnly.test(mixed, none)).as("all_of: part came from an event ticket").isFalse();
        assertThat(Condition.FundedBy.anyOf("ticket_event").test(mixed, none)).isTrue();
        assertThat(premiumOnly.test(free, none)).as("no cost matches neither").isFalse();
        assertThat(Condition.FundedBy.anyOf("premium_paid").test(free, none)).isFalse();
    }

    @Test
    void ruleSetsLimitHowDeepRollsGo() {
        RewardRuleSet inner = RewardRuleSet.of("inner", 1, RuleGroup.all("again",
                Rule.of(Condition.always(), new Action.Roll(ReferenceRules.cosmeticRoll(), null))));
        Rule outerRule = Rule.of(Condition.always(), new Action.Roll(ReferenceRules.cosmeticRoll(), inner));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> RewardRuleSet.of("outer", 1, RuleGroup.all("roll", outerRule)))
                .withMessage("Rule set outer rolls 2 level(s) deep, more than its max roll depth of 1");
        RewardRuleSet deep = new RewardRuleSet(new RuleSetId("outer"), 1, List.of(RuleGroup.all("roll", outerRule)), 2);
        assertThat(deep.rollDepth()).isEqualTo(2);
        assertThat(inner.rollDepth()).isEqualTo(1);
    }

    @Test
    void ruleStructureIsChecked() {
        assertThatIllegalArgumentException().isThrownBy(() -> new RuleGroup("empty", RuleGroup.Match.ALL, List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Rule(Condition.always(), List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> Action.GrantCurrency.of("gold", 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new Action.GrantItem(item("x"), 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new Condition.Rarity(5, 4));
        assertThatIllegalArgumentException().isThrownBy(() -> Condition.Any.of());
        assertThatIllegalArgumentException().isThrownBy(() -> RewardRuleSet.of("dup", 1,
                RuleGroup.all("a", Rule.of(Condition.always(), Action.GrantCurrency.of("gold", 1))),
                RuleGroup.all("a", Rule.of(Condition.always(), Action.GrantCurrency.of("gold", 1)))));
    }

    private static void assertMatches(Condition condition, PullEvent... events) {
        for (PullEvent event : events) {
            assertThat(condition.test(event, ReferenceRules.CATALOG)).as("%s on %s", condition, event.result().item()).isTrue();
        }
    }

    private static List<String> currencies(RewardRuleSet rules, PullEvent event) {
        return RuleEvaluator.evaluate(rules, event, ItemCatalog.NONE).grants().stream()
                .filter(grant -> grant instanceof Grant.CurrencyGrant)
                .map(grant -> (Grant.CurrencyGrant) grant)
                .map(grant -> grant.currency() + ":" + grant.amount().value())
                .toList();
    }

    static EventBuilder event(int rarity, String item, CategoryId category) {
        return new EventBuilder(rarity, item(item), category);
    }

    static final class EventBuilder {
        private final int rarity;
        private final ItemId item;
        private final CategoryId category;
        private boolean featured;
        private PityTrigger pity = PityTrigger.NONE;
        private List<CounterKey> guarantees = List.of();
        private List<Funding> funding = List.of();

        EventBuilder(int rarity, ItemId item, CategoryId category) {
            this.rarity = rarity;
            this.item = item;
            this.category = category;
        }

        EventBuilder featured() {
            featured = true;
            return this;
        }

        EventBuilder pity(PityTrigger trigger) {
            pity = trigger;
            return this;
        }

        EventBuilder guarantee(CounterKey... counters) {
            guarantees = List.of(counters);
            return this;
        }

        EventBuilder funded(Funding... parts) {
            funding = Arrays.asList(parts);
            return this;
        }

        PullEvent build() {
            RollResult result = new RollResult(rarity, item, category, featured, List.of(), null, pity, guarantees);
            return new PullEvent(RollKind.MAIN, 0, ReferenceRules.LIMITED_BANNER, new RateTableId("limited_char"), 1,
                    new PityPoolId("limited_char"), result, funding);
        }
    }
}
