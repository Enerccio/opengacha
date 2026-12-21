package org.opengacha.wallet;

/** What a player in debt can be kept from doing. Buying currency with real money is never one of them. */
public enum DebtBlock {
    PULL,
    /** Spending any premium currency, on anything. */
    SPEND_PREMIUM,
    EXCHANGE_SHOP
}
