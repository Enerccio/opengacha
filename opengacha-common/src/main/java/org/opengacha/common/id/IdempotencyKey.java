package org.opengacha.common.id;

import java.util.regex.Pattern;

/**
 * Client-supplied key that makes a request safe to retry: the same key always returns the result
 * of the first attempt.
 */
public record IdempotencyKey(String value) {

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._:\\-]{1,128}");

    public IdempotencyKey {
        if (value == null || !VALID.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    "Idempotency key must be 1-128 characters of [A-Za-z0-9._:-]");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
