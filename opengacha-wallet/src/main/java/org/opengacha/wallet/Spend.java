package org.opengacha.wallet;

import java.util.Objects;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.value.Amount;

/** A request to debit currency, such as the cost of a pull or a shop purchase. */
public record Spend(CurrencyId currency, Amount amount, SourceType sourceType, SourceRef sourceRef, Restriction restriction) {

    public Spend {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(sourceType, "sourceType");
        Objects.requireNonNull(sourceRef, "sourceRef");
        Objects.requireNonNull(restriction, "restriction");
        if (amount.isZero()) {
            throw new IllegalArgumentException("A spend must be positive");
        }
    }

    public static Spend of(CurrencyId currency, long amount, SourceType sourceType, SourceRef sourceRef) {
        return new Spend(currency, new Amount(amount), sourceType, sourceRef, Restriction.ANY);
    }

    public Spend only(Restriction restriction) {
        return new Spend(currency, amount, sourceType, sourceRef, restriction);
    }
}
