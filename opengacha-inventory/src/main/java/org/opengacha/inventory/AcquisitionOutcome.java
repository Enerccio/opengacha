package org.opengacha.inventory;

/** What a received copy of an item was to the account (design §8.4). */
public enum AcquisitionOutcome {
    /** The first copy. */
    NEW,
    /** A further copy, kept, up to the rules' max_copies. */
    DUPLICATE,
    /** A copy beyond max_copies: not kept, converted into its on_maxed grant. */
    MAXED_CONVERTED
}
