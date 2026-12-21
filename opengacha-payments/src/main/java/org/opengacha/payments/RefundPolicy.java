package org.opengacha.payments;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.wallet.DebtBlock;
import org.opengacha.wallet.DebtTerms;
import org.opengacha.wallet.LotKind;

/**
 * What happens when a purchase is refunded after its currency was spent (design §12). Unspent
 * currency is always taken back.
 *
 * @param gracePeriod how long the player has to cover a debt; null for no deadline
 * @param graceWarning how long before the deadline the player is warned again
 * @param incidentWindow refunds this soon after an incident's first one belong to it
 * @param repeatThreshold the number of incidents that triggers {@code repeatAction}; 0 for never
 * @param repeatWindow how far back incidents count; null for the account's lifetime
 * @param repeatCounts which events make an incident count
 * @param duringDebt what a new incident does while the player is in debt
 */
public record RefundPolicy(
        Mode mode,
        DebtTerms debt,
        @Nullable Duration gracePeriod,
        Duration graceWarning,
        Action onGraceExpired,
        Duration incidentWindow,
        int repeatThreshold,
        @Nullable Duration repeatWindow,
        Set<StoreNotification.Kind> repeatCounts,
        Action repeatAction,
        Action duringDebt) {

    public enum Mode {
        /** The spent part becomes a debt. */
        NEGATIVE_BALANCE,
        /** The spent part is let go, and the account flagged for an admin. */
        FLAG_ONLY
    }

    public enum Action { FLAG, DISABLE_ACCOUNT }

    /** Debt that blocks pulling and that any currency covers; accounts are only ever flagged. */
    public static final RefundPolicy DEFAULT = new RefundPolicy(Mode.NEGATIVE_BALANCE,
            new DebtTerms(Set.of(LotKind.PAID, LotKind.FREE), Set.of(DebtBlock.PULL)),
            null, Duration.ofDays(3), Action.DISABLE_ACCOUNT, Duration.ofHours(72), 2, null,
            Set.of(StoreNotification.Kind.CHARGEBACK, StoreNotification.Kind.REFUND), Action.FLAG, Action.FLAG);

    public RefundPolicy {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(debt, "debt");
        Objects.requireNonNull(onGraceExpired, "onGraceExpired");
        Objects.requireNonNull(repeatAction, "repeatAction");
        Objects.requireNonNull(duringDebt, "duringDebt");
        repeatCounts = Set.copyOf(repeatCounts);
        if (gracePeriod != null && !gracePeriod.isPositive()) {
            throw new IllegalArgumentException("The grace period must be positive; leave it out for no deadline");
        }
        if (graceWarning.isNegative() || incidentWindow.isNegative() || (repeatWindow != null && !repeatWindow.isPositive())) {
            throw new IllegalArgumentException("Refund policy durations must not be negative");
        }
        if (repeatThreshold < 0) {
            throw new IllegalArgumentException("The repeat threshold must be 0 (never) or more");
        }
        if (repeatCounts.contains(StoreNotification.Kind.PARTIAL_REFUND)) {
            throw new IllegalArgumentException("Partial refunds are reviewed by hand and never count as an incident");
        }
    }
}
