package org.opengacha.engine.rules;

import java.util.Objects;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.value.Amount;

/** A reward a rule produced. The service grants it through the single grant path. */
public sealed interface Grant {

    RuleRef source();

    record CurrencyGrant(CurrencyId currency, Amount amount, RuleRef source) implements Grant {
        public CurrencyGrant {
            Objects.requireNonNull(currency, "currency");
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(source, "source");
        }
    }

    record ItemGrant(ItemId item, int count, RuleRef source) implements Grant {
        public ItemGrant {
            Objects.requireNonNull(item, "item");
            Objects.requireNonNull(source, "source");
        }
    }
}
