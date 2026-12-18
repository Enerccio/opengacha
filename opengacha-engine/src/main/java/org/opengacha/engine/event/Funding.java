package org.opengacha.engine.event;

import java.util.Objects;
import org.opengacha.common.id.FundingSource;
import org.opengacha.common.value.Amount;

/** The part of a pull's cost that came from one source, e.g. 100 {@code premium_paid}. */
public record Funding(FundingSource source, Amount amount) {

    public Funding {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(amount, "amount");
        if (amount.value() == 0) {
            throw new IllegalArgumentException("Funding from " + source + " must be above 0");
        }
    }

    public static Funding of(String source, long amount) {
        return new Funding(new FundingSource(source), new Amount(amount));
    }
}
