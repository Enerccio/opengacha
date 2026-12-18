package org.opengacha.engine.rules;

import java.util.ArrayList;
import java.util.List;
import org.opengacha.engine.event.PullEvent;

/** Applies a reward rule set to one event. Pure: the same event always gives the same result. */
public final class RuleEvaluator {

    private RuleEvaluator() {}

    /**
     * Groups are evaluated in order. Within a group, {@code ALL} fires every matching rule and
     * {@code FIRST} only the first. A fired rule's actions run in order.
     */
    public static Evaluation evaluate(RewardRuleSet ruleSet, PullEvent event, ItemCatalog catalog) {
        List<Grant> grants = new ArrayList<>();
        List<Evaluation.SecondaryRoll> rolls = new ArrayList<>();
        for (RuleGroup group : ruleSet.groups()) {
            for (int index = 0; index < group.rules().size(); index++) {
                Rule rule = group.rules().get(index);
                if (!rule.when().test(event, catalog)) {
                    continue;
                }
                RuleRef source = new RuleRef(ruleSet.id(), ruleSet.version(), group.id(), index);
                for (Action action : rule.actions()) {
                    switch (action) {
                        case Action.GrantCurrency currency ->
                            grants.add(new Grant.CurrencyGrant(currency.currency(), currency.amount(), source));
                        case Action.GrantItem item -> grants.add(new Grant.ItemGrant(item.item(), item.count(), source));
                        case Action.Roll roll -> rolls.add(new Evaluation.SecondaryRoll(roll, source));
                    }
                }
                if (group.match() == RuleGroup.Match.FIRST) {
                    break;
                }
            }
        }
        return new Evaluation(grants, rolls);
    }
}
