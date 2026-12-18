package org.opengacha.account;

import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;

/** ISO 3166-1 alpha-2 country codes. */
final class Countries {

    private static final Set<String> CODES = Locale.getISOCountries(Locale.IsoCountryCode.PART1_ALPHA2);

    private Countries() {}

    static @Nullable String validated(@Nullable String code, String field) {
        if (code == null) {
            return null;
        }
        String upper = code.strip().toUpperCase(Locale.ROOT);
        if (!CODES.contains(upper)) {
            throw new DomainException(new DomainError.Validation(field, "not an ISO 3166-1 alpha-2 country code: '" + code + "'"));
        }
        return upper;
    }
}
