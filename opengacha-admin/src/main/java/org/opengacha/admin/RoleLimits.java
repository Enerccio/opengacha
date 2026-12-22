package org.opengacha.admin;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.rewards.GrantLine;

/**
 * What an admin may give away on their own in 24 hours, over all players, by currency or
 * {@code item:<pattern>} (design §11.6). What is not listed needs a second person, whatever the
 * amount. The grant source's own policy applies on top.
 *
 * @param perDay the limits; null for none
 */
public record RoleLimits(@Nullable Map<String, Long> perDay) {

    public static final RoleLimits NONE = new RoleLimits(null);

    public RoleLimits {
        if (perDay != null) {
            perDay = Map.copyOf(perDay);
            perDay.forEach((subject, amount) -> {
                if (Objects.requireNonNull(amount, subject) < 0) {
                    throw new IllegalArgumentException("The limit of " + subject + " must not be negative");
                }
            });
        }
    }

    /**
     * Why the lines are too much, or null if they are not.
     *
     * @param given what the admin already gave in the last 24 hours
     */
    @Nullable String refusal(List<GrantLine> lines, List<GrantLine> given) {
        if (perDay == null) {
            return null;
        }
        for (GrantLine line : lines) {
            if (perDay.keySet().stream().noneMatch(subject -> line.quantityOf(subject) > 0)) {
                return "Your role may not give this on its own";
            }
        }
        for (var limit : perDay.entrySet()) {
            long now = sum(lines, limit.getKey());
            long before = sum(given, limit.getKey());
            if (now > 0 && Math.addExact(before, now) > limit.getValue()) {
                return "Your role may give " + limit.getValue() + " of " + limit.getKey() + " in 24 hours on its own; you gave " + before + " already";
            }
        }
        return null;
    }

    private static long sum(List<GrantLine> lines, String subject) {
        return lines.stream().mapToLong(line -> line.quantityOf(subject)).sum();
    }
}
