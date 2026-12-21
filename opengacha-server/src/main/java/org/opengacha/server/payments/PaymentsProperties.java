package org.opengacha.server.payments;

import java.time.Duration;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.payments.RefundPolicy;
import org.opengacha.payments.store.StoreNotification;
import org.opengacha.wallet.DebtBlock;
import org.opengacha.wallet.DebtTerms;
import org.opengacha.wallet.LotKind;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Real-money purchases, under {@code opengacha.payments}. A store is enabled by configuring it;
 * none is by default.
 *
 * @param fakeStores accepts made-up receipts for every store that is not configured: local
 *     development and tests only
 * @param processInterval how often this server processes stored refunds and grace periods; 1
 *     minute if omitted, 0 to leave it to other servers
 */
@ConfigurationProperties("opengacha.payments")
record PaymentsProperties(
        @Nullable Apple apple,
        @Nullable Google google,
        @Nullable Web web,
        @Nullable Boolean fakeStores,
        @Nullable Duration processInterval,
        @Nullable Refund refundPolicy) {

    /** @param rootCertificate file with Apple's root certificate (Apple Root CA - G3), DER or PEM */
    record Apple(@Nullable String bundleId, @Nullable String rootCertificate, @Nullable Boolean allowSandbox) {}

    /**
     * @param serviceAccountFile the service account's JSON key file
     * @param pushAudience audience of the Pub/Sub push subscription's tokens
     * @param pushEmail service account the push subscription authenticates as
     */
    record Google(@Nullable String packageName, @Nullable String serviceAccountFile, @Nullable String pushAudience,
            @Nullable String pushEmail, @Nullable Boolean allowTest) {}

    /** @param secret shared with the web shop, which signs its messages with it; at least 32 characters */
    record Web(@Nullable String secret) {
        @Override
        public String toString() {
            return "Web[]"; // never the secret
        }
    }

    /** The clawback policy (design §12); anything left out keeps {@link RefundPolicy#DEFAULT}. */
    record Refund(RefundPolicy.@Nullable Mode mode, @Nullable Set<DebtBlock> blockWhileNegative, @Nullable Set<LotKind> debtCoveredBy,
            @Nullable Duration gracePeriod, @Nullable Duration graceWarning, RefundPolicy.@Nullable Action onGraceExpired,
            @Nullable Duration incidentWindow, @Nullable Repeat repeat, RefundPolicy.@Nullable Action duringDebt) {}

    record Repeat(@Nullable Integer threshold, @Nullable Duration window, @Nullable Set<StoreNotification.Kind> counts,
            RefundPolicy.@Nullable Action action) {}

    boolean fakes() {
        return Boolean.TRUE.equals(fakeStores);
    }

    Duration interval() {
        return or(processInterval, Duration.ofMinutes(1));
    }

    RefundPolicy policy() {
        RefundPolicy d = RefundPolicy.DEFAULT;
        if (refundPolicy == null) {
            return d;
        }
        Refund r = refundPolicy;
        Repeat repeat = r.repeat() == null ? new Repeat(null, null, null, null) : r.repeat();
        try {
            return new RefundPolicy(or(r.mode(), d.mode()),
                    new DebtTerms(or(r.debtCoveredBy(), d.debt().coveredBy()), or(r.blockWhileNegative(), d.debt().blocks())),
                    r.gracePeriod(), or(r.graceWarning(), d.graceWarning()), or(r.onGraceExpired(), d.onGraceExpired()),
                    or(r.incidentWindow(), d.incidentWindow()), or(repeat.threshold(), d.repeatThreshold()), repeat.window(),
                    or(repeat.counts(), d.repeatCounts()), or(repeat.action(), d.repeatAction()), or(r.duringDebt(), d.duringDebt()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("opengacha.payments.refund-policy: " + e.getMessage(), e);
        }
    }

    private static <T> T or(@Nullable T value, T fallback) {
        return value == null ? fallback : value;
    }
}
