package org.opengacha.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.opengacha.engine.ReferenceTables.ARIA;
import static org.opengacha.engine.ReferenceTables.BOW;
import static org.opengacha.engine.ReferenceTables.HALBERD;
import static org.opengacha.engine.ReferenceTables.item;
import static org.opengacha.engine.ReferenceTables.state;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.opengacha.common.id.ItemId;
import org.opengacha.engine.table.RateTable;

/** Plan 2.6: exact odds by tier and item. */
class ProbabilitiesTest {

    @Test
    void baseOddsOfTheLimitedCharacterTable() {
        ProbabilityTable odds = Probabilities.base(ReferenceTables.limitedCharacter());

        assertThat(odds.tier(5)).isEqualTo(Fraction.of(6, 1000));
        assertThat(odds.tier(4)).isEqualTo(Fraction.of(51, 1000));
        assertThat(odds.tier(3)).isEqualTo(Fraction.of(943, 1000));

        ItemProbability aria = odds.item(ARIA).orElseThrow();
        assertThat(aria.probability()).isEqualTo(Fraction.of(3, 1000));
        assertThat(aria.featured()).isTrue();
        assertThat(aria.sources()).containsExactly("featured");
        assertThat(odds.item(item("char_a")).orElseThrow().probability()).isEqualTo(Fraction.of(3, 7000));
        assertThat(odds.item(item("char_x")).orElseThrow().probability()).isEqualTo(Fraction.of(17, 2000));
        // 4★ off-rate: 2.55 % over the 4 standard items that are not featured
        assertThat(odds.item(item("char_m")).orElseThrow().probability()).isEqualTo(Fraction.of(51, 8000));
        assertThat(odds.item(item("wpn_3a")).orElseThrow().probability()).isEqualTo(Fraction.of(943, 5000));
        assertThat(odds.items()).hasSize(1 + 7 + 3 + 4 + 5);
        assertThat(odds.items().getFirst().item()).isEqualTo(ARIA);
        assertThat(odds.total()).isEqualTo(Fraction.ONE);
    }

    @Test
    void reproducesTheDesignExample() {
        // design.md §7.5: two featured items, off-rate pools weighted 3:1
        ProbabilityTable odds = Probabilities.base(ReferenceTables.multiFeatured());

        ItemProbability aria = odds.item(ARIA).orElseThrow();
        assertThat(aria.probability()).isEqualTo(Fraction.of(3, 2000));
        assertThat(aria.probability().ppm()).isEqualTo(1500);
        ItemProbability charA = odds.item(item("char_a")).orElseThrow();
        assertThat(charA.probability()).isEqualTo(Fraction.of(9, 32000));
        assertThat(charA.probability().ppm()).isEqualTo(281);
        assertThat(charA.sources()).containsExactly("pool_standard_5_full");

        // in both pools: one row, summed
        ItemProbability charH = odds.item(item("char_h")).orElseThrow();
        assertThat(charH.probability()).isEqualTo(Fraction.of(17, 32000));
        assertThat(charH.sources()).containsExactly("pool_standard_5_full", "pool_winter_rerun_5");
    }

    @Test
    void currentOddsFollowTheGuarantee() {
        ProbabilityTable odds = Probabilities.current(ReferenceTables.limitedCharacter(), state("lost_5050", 1), null);

        assertThat(odds.item(ARIA).orElseThrow().probability()).isEqualTo(Fraction.of(6, 1000));
        assertThat(odds.item(item("char_a"))).as("off-rate items can't come up").isEmpty();
    }

    @Test
    void currentOddsFollowTheTarget() {
        ProbabilityTable odds = Probabilities.current(ReferenceTables.limitedWeapon(), state("w_fate", 1), BOW);

        assertThat(odds.item(BOW).orElseThrow().probability()).isEqualTo(Fraction.of(7, 1000));
        assertThat(odds.item(HALBERD)).isEmpty();

        ProbabilityTable untargeted = Probabilities.current(ReferenceTables.limitedWeapon(), state("w_fate", 1), null);
        assertThat(untargeted.item(HALBERD).orElseThrow().probability())
                .isEqualTo(untargeted.item(BOW).orElseThrow().probability());
    }

    @Test
    void hardPityMakesTheTierCertain() {
        ProbabilityTable odds = Probabilities.current(ReferenceTables.limitedCharacter(), state("since_5", 89), null);

        assertThat(odds.tier(5)).isEqualTo(Fraction.ONE);
        assertThat(odds.item(ARIA).orElseThrow().probability()).isEqualTo(Fraction.of(1, 2));
    }

    static Stream<Arguments> tablesAndStates() {
        List<PityState> states = List.of(
                PityState.EMPTY,
                state("since_5", 80, "since_4", 9, "lost_5050", 1),
                state("w_since_5", 70, "w_fate", 1),
                state("std_since_5", 89, "std_no_wpn_5", 2));
        return ReferenceTables.all().stream()
                .flatMap(table -> states.stream().map(state -> Arguments.of(table, state)));
    }

    @ParameterizedTest
    @MethodSource("tablesAndStates")
    void itemOddsAddUpToTheirTierAndTiersAddUpToOne(RateTable table, PityState state) {
        ItemId target = table.targetableItems().stream().findFirst().orElse(null);
        ProbabilityTable odds = Probabilities.current(table, state, target);

        assertThat(odds.total()).isEqualTo(Fraction.ONE);
        assertThat(odds.tiers().stream().map(TierProbability::probability).reduce(Fraction.ZERO, Fraction::plus))
                .isEqualTo(Fraction.ONE);
        for (TierProbability tier : odds.tiers()) {
            Fraction items = odds.items().stream()
                    .filter(row -> row.rarity() == tier.rarity())
                    .map(ItemProbability::probability)
                    .reduce(Fraction.ZERO, Fraction::plus);
            assertThat(items).as("tier %s", tier.rarity()).isEqualTo(tier.probability());
        }
    }
}
