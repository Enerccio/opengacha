package org.opengacha.engine.rules;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.value.Amount;
import org.opengacha.engine.table.RateTable;

/** What a rule does when it fires. A closed set. */
public sealed interface Action {

    /** Grant an amount of a currency. */
    record GrantCurrency(CurrencyId currency, Amount amount) implements Action {
        public GrantCurrency {
            Objects.requireNonNull(currency, "currency");
            Objects.requireNonNull(amount, "amount");
            if (amount.value() == 0) {
                throw new IllegalArgumentException("Grant of " + currency + " must be above 0");
            }
        }

        public static GrantCurrency of(String currency, long amount) {
            return new GrantCurrency(new CurrencyId(currency), new Amount(amount));
        }
    }

    /** Grant copies of an item. They go through item acquisition like any other item. */
    record GrantItem(ItemId item, int count) implements Action {
        public GrantItem {
            Objects.requireNonNull(item, "item");
            if (count < 1) {
                throw new IllegalArgumentException("Grant of " + item + " must be at least 1, got: " + count);
            }
        }
    }

    /**
     * Run a secondary roll on another rate table (design §6.6), for free. Its own reward rules, if
     * any, apply to its result.
     */
    record Roll(RateTable table, @Nullable RewardRuleSet rules) implements Action {
        public Roll {
            Objects.requireNonNull(table, "table");
        }
    }
}
