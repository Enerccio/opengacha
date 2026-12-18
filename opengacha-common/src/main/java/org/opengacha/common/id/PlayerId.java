package org.opengacha.common.id;

/**
 * ID of a player account. The top 15 bits (below the sign bit) hold the {@link RegionId}, the low
 * 48 bits a region-local number, so a request can be routed to its region without a lookup.
 */
public record PlayerId(long value) {

    private static final int LOCAL_BITS = 48;

    /** Largest region-local number. */
    public static final long MAX_LOCAL = (1L << LOCAL_BITS) - 1;

    public PlayerId {
        if (value <= 0) {
            throw new IllegalArgumentException("Player ID must be positive, got: " + value);
        }
        long region = value >>> LOCAL_BITS;
        if (region < 1) {
            throw new IllegalArgumentException("Player ID carries no region: " + value);
        }
        if ((value & MAX_LOCAL) == 0) {
            throw new IllegalArgumentException("Player ID carries no local number: " + value);
        }
    }

    public static PlayerId of(RegionId region, long local) {
        if (local < 1 || local > MAX_LOCAL) {
            throw new IllegalArgumentException(
                    "Local player number must be between 1 and " + MAX_LOCAL + ", got: " + local);
        }
        return new PlayerId(((long) region.value() << LOCAL_BITS) | local);
    }

    public RegionId region() {
        return new RegionId((int) (value >>> LOCAL_BITS));
    }

    public long local() {
        return value & MAX_LOCAL;
    }

    @Override
    public String toString() {
        return Long.toString(value);
    }
}
