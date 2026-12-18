package org.opengacha.common.id;

/**
 * Reference to whatever caused a grant or ledger entry: a pull ID, a store transaction ID, a mail
 * campaign, a quest. Together with the source type it makes grants idempotent.
 */
public record SourceRef(String value) {

    public static final int MAX_LENGTH = 200;

    public SourceRef {
        if (value == null || value.isBlank() || value.length() > MAX_LENGTH) {
            throw new IllegalArgumentException(
                    "Source reference must be 1-" + MAX_LENGTH + " non-blank characters");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
