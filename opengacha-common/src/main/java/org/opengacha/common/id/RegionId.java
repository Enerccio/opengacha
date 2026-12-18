package org.opengacha.common.id;

/**
 * Numeric ID of a server region. It fits in 15 bits so it can be embedded in a {@link PlayerId}.
 */
public record RegionId(int value) {

    public static final int MAX = 0x7FFF;

    public RegionId {
        if (value < 1 || value > MAX) {
            throw new IllegalArgumentException("Region ID must be between 1 and " + MAX + ", got: " + value);
        }
    }

    @Override
    public String toString() {
        return Integer.toString(value);
    }
}
