package org.opengacha.wallet;

/** What happened to the part of a grant above the currency's cap. */
public enum OverflowAction {
    CONVERT,
    DISCARD
}
