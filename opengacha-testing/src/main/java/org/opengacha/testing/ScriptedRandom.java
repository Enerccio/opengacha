package org.opengacha.testing;

import java.util.ArrayDeque;
import java.util.Deque;
import org.opengacha.common.random.RandomSource;

/**
 * Randomness that returns exactly the values a test scripted, in order. Use it to pin a roll to a
 * specific outcome ("the 5-star roll hits, then the 50/50 loses").
 *
 * <p>It fails loudly when the code asks for more values than were scripted, or for a value that
 * does not fit the requested bound, so a test notices when the code under test starts consuming
 * randomness differently.
 */
public final class ScriptedRandom implements RandomSource {

    private final Deque<Long> values = new ArrayDeque<>();
    private int consumed;

    private ScriptedRandom() {}

    public static ScriptedRandom of(long... values) {
        ScriptedRandom random = new ScriptedRandom();
        return random.then(values);
    }

    /** Appends more scripted values. */
    public ScriptedRandom then(long... more) {
        for (long value : more) {
            values.add(value);
        }
        return this;
    }

    @Override
    public synchronized int nextInt(int bound) {
        if (bound <= 0) {
            throw new IllegalArgumentException("Bound must be positive, got: " + bound);
        }
        long value = next("nextInt(" + bound + ")");
        if (value < 0 || value >= bound) {
            throw new AssertionError("Scripted value #" + consumed + " is " + value
                    + ", which is outside [0, " + bound + ") requested by nextInt");
        }
        return (int) value;
    }

    @Override
    public synchronized long nextLong() {
        return next("nextLong()");
    }

    /** How many scripted values have not been used yet. */
    public synchronized int remaining() {
        return values.size();
    }

    /** Fails if the code under test used fewer random values than the test scripted. */
    public synchronized void assertExhausted() {
        if (!values.isEmpty()) {
            throw new AssertionError(values.size() + " scripted random value(s) were never used: " + values);
        }
    }

    private long next(String call) {
        Long value = values.poll();
        if (value == null) {
            throw new AssertionError(
                    "Scripted random is exhausted after " + consumed + " value(s); " + call + " asked for one more");
        }
        consumed++;
        return value;
    }
}
