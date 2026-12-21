package org.opengacha.wallet;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.value.Amount;
import org.opengacha.common.value.Money;

/**
 * A request to credit currency.
 *
 * @param unitValue for paid lots, the money paid per unit, if it is a whole number of minor units;
 *     absent for free. The exact price of a store purchase is on the purchase.
 * @param expiresAt when the granted lot expires; null for never
 */
public record Grant(
        CurrencyId currency,
        Amount amount,
        LotKind kind,
        SourceType sourceType,
        SourceRef sourceRef,
        Platform platform,
        @Nullable Money unitValue,
        @Nullable Instant expiresAt) {

    public Grant {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(sourceType, "sourceType");
        Objects.requireNonNull(sourceRef, "sourceRef");
        Objects.requireNonNull(platform, "platform");
        if (amount.isZero()) {
            throw new IllegalArgumentException("A grant must be positive");
        }
        if (kind == LotKind.FREE && unitValue != null) {
            throw new IllegalArgumentException("Free grants have no unit value");
        }
        if (kind == LotKind.PAID && platform == Platform.NONE) {
            throw new IllegalArgumentException("Paid grants need the platform they were bought on");
        }
    }

    /** Free currency from any source, with no expiry. */
    public static Grant free(CurrencyId currency, long amount, SourceType sourceType, SourceRef sourceRef) {
        return new Grant(currency, new Amount(amount), LotKind.FREE, sourceType, sourceRef, Platform.NONE, null, null);
    }

    /** Paid currency from a store purchase. */
    public static Grant paid(CurrencyId currency, long amount, SourceRef purchase, Platform platform, @Nullable Money unitValue) {
        return new Grant(currency, new Amount(amount), LotKind.PAID, SourceType.IAP, purchase, platform, unitValue, null);
    }

    public Grant expiringAt(Instant expiry) {
        return new Grant(currency, amount, kind, sourceType, sourceRef, platform, unitValue, expiry);
    }
}
