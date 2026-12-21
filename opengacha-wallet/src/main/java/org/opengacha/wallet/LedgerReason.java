package org.opengacha.wallet;

/** The kind of change a ledger entry records. */
public enum LedgerReason {
    GRANT,
    SPEND,
    /** Lots reached their expiry. */
    EXPIRY,
    /** The currency's scope ended: its balance was converted or expired. */
    SCOPE_END,
    /** Currency credited by a conversion: from an overflow or a scope end. */
    CONVERSION,
    /** Unspent currency of a refunded purchase, taken back. */
    REFUND
}
