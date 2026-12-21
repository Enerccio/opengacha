package org.opengacha.wallet;

/**
 * What caused a ledger entry. Together with a {@link org.opengacha.common.id.SourceRef} it
 * identifies the cause, and makes a grant idempotent.
 */
public enum SourceType {
    /** A store purchase. */
    IAP,
    EVENT,
    LOGIN,
    REFUND_REVERSAL,
    /** A pull reward rule (design §8.3). */
    PULL_REWARD,
    /** Item acquisition, such as duplicate conversion (design §8.4). */
    ACQUISITION,
    SHOP,
    PROMO_CODE,
    ADMIN_GRANT,
    MAIL,
    SERVICE,
    /** The cost of a pull. */
    PULL,
    /** Currency converted at the end of its scope. */
    SCOPE_CONVERSION,
    /** Currency converted because a grant went over a cap. */
    OVERFLOW_CONVERSION,
    /** Lots that reached their expiry. */
    EXPIRY,
    /** Paying down a debt left by a refund. */
    DEBT
}
