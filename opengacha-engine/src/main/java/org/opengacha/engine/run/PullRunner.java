package org.opengacha.engine.run;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.random.RandomSource;
import org.opengacha.engine.PityState;
import org.opengacha.engine.PullEngine;
import org.opengacha.engine.PullOutcome;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.event.PullEvent;
import org.opengacha.engine.event.RollKind;
import org.opengacha.engine.rules.Evaluation;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.rules.RuleEvaluator;
import org.opengacha.engine.table.RateTable;

/**
 * Runs a batch of pulls with their reward rules and secondary rolls. Pure, like the engine.
 *
 * <p>Order, which is also the order of random draws: for each pull, the main roll, then its rules,
 * then each secondary roll the rules asked for, in rule order, each followed by its own rules and
 * secondary rolls (depth first). A secondary roll uses the pity state of its own table's pool,
 * inherits the parent's funding, and never uses the player's target.
 */
public final class PullRunner {

    private final PullSetup setup;
    private final RandomSource random;
    private PityStates states;

    private PullRunner(PullSetup setup, PityStates states, RandomSource random) {
        this.setup = setup;
        this.states = states;
        this.random = random;
    }

    /**
     * @param fundingPerPull one entry per pull, in order: where that pull's cost came from
     * @param target the player's chosen target for a targeted table; null for none
     */
    public static BatchResult run(
            PullSetup setup,
            PityStates states,
            List<List<Funding>> fundingPerPull,
            RandomSource random,
            @Nullable ItemId target) {
        if (fundingPerPull.isEmpty()) {
            throw new IllegalArgumentException("A batch needs at least one pull");
        }
        PullRunner runner = new PullRunner(setup, states, random);
        List<PullRecord> pulls = new ArrayList<>();
        for (List<Funding> funding : fundingPerPull) {
            pulls.add(runner.roll(setup.table(), setup.rules(), 0, funding, target));
        }
        return new BatchResult(pulls, runner.states);
    }

    private PullRecord roll(
            RateTable table, @Nullable RewardRuleSet rules, int depth, List<Funding> funding, @Nullable ItemId target) {
        PityState before = states.get(table.pityPool());
        PullOutcome outcome = PullEngine.pull(table, before, random, target);
        states = states.with(table.pityPool(), outcome.state());
        PullEvent event = new PullEvent(
                depth == 0 ? RollKind.MAIN : RollKind.SECONDARY,
                depth,
                setup.banner(),
                table.id(),
                table.version(),
                table.pityPool(),
                outcome.result(),
                funding);

        Evaluation evaluation = rules == null ? Evaluation.NONE : RuleEvaluator.evaluate(rules, event, setup.catalog());
        List<PullRecord> secondary = new ArrayList<>();
        for (Evaluation.SecondaryRoll roll : evaluation.rolls()) {
            secondary.add(roll(roll.roll().table(), roll.roll().rules(), depth + 1, funding, null));
        }
        return new PullRecord(event, evaluation.grants(), before, outcome.state(), secondary);
    }
}
