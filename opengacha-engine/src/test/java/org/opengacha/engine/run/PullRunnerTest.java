package org.opengacha.engine.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.opengacha.engine.ReferenceTables.BOW;
import static org.opengacha.engine.ReferenceTables.item;
import static org.opengacha.engine.ReferenceTables.state;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.engine.ReferenceRules;
import org.opengacha.engine.ReferenceTables;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.event.RollKind;
import org.opengacha.engine.rules.Grant;
import org.opengacha.engine.rules.ItemCatalog;
import org.opengacha.testing.ScriptedRandom;

/** Plan 3.3: a pull with its rules and the secondary rolls they trigger. */
class PullRunnerTest {

    private static final List<Funding> PAID = List.of(Funding.of("premium_paid", 160));
    private static final PityPoolId LIMITED = new PityPoolId("limited_char");

    @Test
    void aMissedTopTierTriggersAConsolationRoll() {
        // main: tier 3★, item 2; secondary: tier 1 (2 %), item 1 of 3 cosmetics
        ScriptedRandom random = ScriptedRandom.of(999_999, 2, 0, 1);

        BatchResult batch = PullRunner.run(ReferenceRules.limitedSetup(), PityStates.EMPTY, List.of(PAID), random, null);
        random.assertExhausted();

        PullRecord main = batch.pulls().getFirst();
        assertThat(main.event().kind()).isEqualTo(RollKind.MAIN);
        assertThat(main.event().result().item()).isEqualTo(item("wpn_3c"));
        assertThat(currencies(main.grants())).containsExactly("spark_limited:1", "exchange_dust:15");
        assertThat(main.pityBefore()).isEqualTo(ReferenceTables.state());
        assertThat(main.pityAfter()).isEqualTo(state("since_5", 1, "since_4", 1));

        PullRecord secondary = main.secondary().getFirst();
        assertThat(secondary.event().kind()).isEqualTo(RollKind.SECONDARY);
        assertThat(secondary.event().depth()).isEqualTo(1);
        assertThat(secondary.event().table()).isEqualTo(new RateTableId("cosmetic_roll"));
        assertThat(secondary.event().fundedBy()).as("inherited from the parent").isEqualTo(PAID);
        assertThat(secondary.event().banner()).isEqualTo(ReferenceRules.LIMITED_BANNER);
        assertThat(secondary.event().result().item()).isEqualTo(item("cos_b"));
        assertThat(currencies(secondary.grants())).containsExactly("cosmetic_token:1");

        assertThat(currencies(main.allGrants())).containsExactly("spark_limited:1", "exchange_dust:15", "cosmetic_token:1");
        assertThat(main.flatten()).hasSize(2);
        assertThat(batch.states().get(LIMITED)).isEqualTo(state("since_5", 1, "since_4", 1));
    }

    @Test
    void aTopTierHitTriggersNoConsolation() {
        ScriptedRandom random = ScriptedRandom.of(0, 0);

        PullRecord main = PullRunner.run(ReferenceRules.limitedSetup(), PityStates.EMPTY, List.of(PAID), random, null)
                .pulls().getFirst();

        assertThat(main.secondary()).isEmpty();
        assertThat(currencies(main.grants())).containsExactly("spark_limited:1", "exchange_star:10");
    }

    @Test
    void aBatchCarriesPityFromPullToPullAndUsesEachPullsFunding() {
        List<Funding> eventTicket = List.of(Funding.of("ticket_event", 1));
        // pull 1: 3★ + secondary nothing; pull 2: 3★ + secondary nothing
        ScriptedRandom random = ScriptedRandom.of(999_999, 0, 999_999, 999_999, 1, 999_999);

        BatchResult batch = PullRunner.run(ReferenceRules.limitedSetup(), PityStates.EMPTY, List.of(PAID, eventTicket), random, null);
        random.assertExhausted();

        assertThat(batch.pulls()).hasSize(2);
        assertThat(batch.pulls().get(1).pityBefore()).isEqualTo(state("since_5", 1, "since_4", 1));
        assertThat(batch.states().get(LIMITED)).isEqualTo(state("since_5", 2, "since_4", 2));
        assertThat(currencies(batch.pulls().get(1).grants())).as("event tickets earn no spark").containsExactly("exchange_dust:15");
        assertThat(batch.pulls().get(1).secondary().getFirst().event().result().item()).isEqualTo(item("nothing"));
    }

    @Test
    void theTargetIsUsedByTheMainRoll() {
        PullSetup weapon = new PullSetup(ReferenceRules.LIMITED_BANNER, ReferenceTables.limitedWeapon(), null, ItemCatalog.NONE);
        PityStates states = PityStates.EMPTY.with(new PityPoolId("limited_weapon"), state("w_fate", 1));

        PullRecord pull = PullRunner.run(weapon, states, List.of(PAID), ScriptedRandom.of(0), BOW).pulls().getFirst();

        assertThat(pull.event().result().item()).isEqualTo(BOW);
        assertThat(pull.grants()).isEmpty();
    }

    private static List<String> currencies(List<Grant> grants) {
        return grants.stream()
                .filter(grant -> grant instanceof Grant.CurrencyGrant)
                .map(grant -> (Grant.CurrencyGrant) grant)
                .map(grant -> grant.currency() + ":" + grant.amount().value())
                .toList();
    }

    static CurrencyId currency(String id) {
        return new CurrencyId(id);
    }
}
