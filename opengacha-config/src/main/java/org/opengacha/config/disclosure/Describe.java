package org.opengacha.config.disclosure;

import java.util.List;
import org.opengacha.engine.PityTrigger;
import org.opengacha.engine.rules.Action;
import org.opengacha.engine.rules.Condition;

/** Reward rules in plain words, for the disclosure. */
final class Describe {

    private Describe() {}

    static String condition(Condition condition) {
        return switch (condition) {
            case Condition.BannerTag c -> "the banner is tagged " + c.tag();
            case Condition.Category c -> "the item is a " + c.category();
            case Condition.Rarity c -> c.min() == c.max() ? "rarity " + c.min()
                    : c.max() == Integer.MAX_VALUE ? "rarity " + c.min() + " or higher"
                    : "rarity " + c.min() + " to " + c.max();
            case Condition.Item c -> "the item is " + c.item();
            case Condition.ItemTag c -> "the item is tagged " + c.tag();
            case Condition.Featured c -> "the item is featured";
            case Condition.PityTriggered c -> "pity applied (" + String.join(" or ",
                    c.triggers().stream().map(PityTrigger::name).map(String::toLowerCase).sorted().toList()) + ")";
            case Condition.GuaranteeUsed c -> "a guarantee was used";
            case Condition.FundedBy c -> (c.match() == Condition.FundedBy.Match.ANY_OF
                    ? "paid at least partly with " : "paid entirely with ")
                    + String.join(" or ", c.sources().stream().map(Object::toString).sorted().toList());
            case Condition.All c -> c.conditions().isEmpty() ? "always" : join(c.conditions(), " and ");
            case Condition.Any c -> join(c.conditions(), " or ");
            case Condition.Not c -> "not (" + condition(c.condition()) + ")";
        };
    }

    static String action(Action action) {
        return switch (action) {
            case Action.GrantCurrency grant -> "+" + grant.amount().value() + " " + grant.currency();
            case Action.GrantItem grant -> "+" + grant.count() + " × " + grant.item();
            case Action.Roll roll -> "a free roll on " + roll.table().id() + " v" + roll.table().version();
        };
    }

    private static String join(List<Condition> conditions, String separator) {
        return String.join(separator, conditions.stream()
                .map(nested -> nested instanceof Condition.All || nested instanceof Condition.Any
                        ? "(" + condition(nested) + ")" : condition(nested))
                .toList());
    }
}
