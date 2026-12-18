package org.opengacha.account;

import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;

/** Display names: optional, 1 to 32 characters after trimming, no control characters. */
final class DisplayNames {

    static final int MAX_LENGTH = 32;

    private DisplayNames() {}

    static @Nullable String validated(@Nullable String name) {
        if (name == null) {
            return null;
        }
        String stripped = name.strip();
        if (stripped.isEmpty() || stripped.codePointCount(0, stripped.length()) > MAX_LENGTH) {
            throw invalid("must be 1 to " + MAX_LENGTH + " characters");
        }
        if (stripped.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
            throw invalid("must not contain control or formatting characters");
        }
        return stripped;
    }

    private static DomainException invalid(String message) {
        return new DomainException(new DomainError.Validation("display_name", "The display name " + message));
    }
}
