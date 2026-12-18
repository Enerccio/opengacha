package org.opengacha.config;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.config.yaml.Location;

/**
 * A currency (design §8.1).
 *
 * @param scope how long the currency lives and which banners share it
 * @param cap the most a player can hold; null for no cap
 * @param onOverflow what happens to a grant above the cap; set exactly when there is a cap
 * @param onScopeEnd what happens to the balance when the scope ends; set exactly when the scope
 *     is not global
 * @param spendOrder which lots a spend takes first
 */
public record CurrencyDef(
        CurrencyId id,
        Kind kind,
        Scope scope,
        @Nullable Long cap,
        @Nullable Policy onOverflow,
        @Nullable Policy onScopeEnd,
        List<SpendGroup> spendOrder,
        Location location) {

    public enum Kind {
        /** Bought with money and also given free: paid and free lots are tracked apart. */
        PREMIUM,
        /** An ordinary currency, always free. */
        STANDARD,
        /** A counter-like currency such as spark points or tickets, always free. */
        TOKEN
    }

    public enum ScopeType { GLOBAL, TAG, POOL, BANNER }

    /** @param ref the tag, pity pool or banner ID; null for global */
    public record Scope(ScopeType type, @Nullable String ref) {
        public static final Scope GLOBAL = new Scope(ScopeType.GLOBAL, null);
    }

    public enum Action { CONVERT, DISCARD, EXPIRE, KEEP }

    /**
     * An overflow or scope-end policy. For {@code CONVERT}, every {@code fromUnits} of this
     * currency become {@code toUnits} of {@code to}; a remainder smaller than {@code fromUnits} is
     * discarded.
     */
    public record Policy(Action action, @Nullable CurrencyId to, int fromUnits, int toUnits) {
        public static Policy of(Action action) {
            return new Policy(action, null, 0, 0);
        }
    }

    public enum SpendGroup {
        /** Free lots with an expiry, soonest first. */
        FREE_EXPIRING,
        /** Free lots without an expiry, oldest first. */
        FREE,
        /** Paid lots: expiring ones first, then oldest first. */
        PAID
    }

    public static final List<SpendGroup> DEFAULT_SPEND_ORDER =
            List.of(SpendGroup.FREE_EXPIRING, SpendGroup.FREE, SpendGroup.PAID);

    public CurrencyDef {
        spendOrder = List.copyOf(spendOrder);
    }

    /** The funding sources a spend of this currency reports: {@code <id>_paid} and {@code <id>_free} for premium. */
    public List<String> fundingSources() {
        return kind == Kind.PREMIUM ? List.of(id.value() + "_paid", id.value() + "_free") : List.of(id.value());
    }
}
