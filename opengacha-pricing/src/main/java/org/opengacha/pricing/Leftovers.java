package org.opengacha.pricing;

import java.util.BitSet;
import java.util.Collection;
import java.util.OptionalLong;

/**
 * The least currency a player is left with when they buy packs only to pay a price, starting from
 * nothing (design §13.3).
 */
public final class Leftovers {

    /** Prices this many times the packs' common step are not searched. */
    private static final long MAX_STEPS = 5_000_000;

    private Leftovers() {}

    /**
     * @param packs how much each pack gives, bonus included; each can be bought any number of times
     * @return empty if there are no packs, or the price is too large to search
     */
    public static OptionalLong least(Collection<Long> packs, long price) {
        long step = packs.stream().mapToLong(Long::longValue).reduce(0, Leftovers::gcd);
        if (step == 0) {
            return OptionalLong.empty();
        }
        long needed = Math.ceilDiv(price, step);
        long largest = packs.stream().mapToLong(Long::longValue).max().orElseThrow() / step;
        if (needed + largest > MAX_STEPS) {
            return OptionalLong.empty();
        }
        int[] sizes = packs.stream().mapToInt(pack -> Math.toIntExact(pack / step)).distinct().toArray();
        BitSet reachable = new BitSet(Math.toIntExact(needed + largest));
        reachable.set(0);
        // buying one more pack once the price is covered never helps, so only sums below it grow
        for (int sum = 0; sum >= 0 && sum < needed; sum = reachable.nextSetBit(sum + 1)) {
            for (int size : sizes) {
                reachable.set(sum + size);
            }
        }
        return OptionalLong.of(reachable.nextSetBit(Math.toIntExact(needed)) * step - price);
    }

    private static long gcd(long a, long b) {
        return b == 0 ? a : gcd(b, a % b);
    }
}
