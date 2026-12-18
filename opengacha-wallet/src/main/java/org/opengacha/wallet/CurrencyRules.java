package org.opengacha.wallet;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;

/**
 * A currency as the catalog stored it (design §8.1). The wallet reads currencies from the
 * database, not from config files, so it always follows the imported catalog.
 */
record CurrencyRules(
        CurrencyId id,
        String kind,
        String scopeType,
        @Nullable Long cap,
        @Nullable Conversion overflow,
        boolean discardOverflow,
        @Nullable String scopeEndAction,
        @Nullable Conversion scopeEnd,
        List<String> spendOrder,
        boolean deprecated) {

    /** Every {@code fromUnits} become {@code toUnits} of {@code to}; a remainder is lost. */
    record Conversion(CurrencyId to, int fromUnits, int toUnits) {
        long convert(long amount) {
            return Math.multiplyExact(amount / fromUnits, (long) toUnits);
        }
    }

    boolean premium() {
        return kind.equals("PREMIUM");
    }

    boolean global() {
        return scopeType.equals("GLOBAL");
    }
}
