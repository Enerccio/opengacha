package org.opengacha.config;

/** What a change between two rate table versions means for players. */
public enum Impact {
    /** No effect on odds or progress, e.g. a new featured item or an added counter. */
    NEUTRAL,
    /** Players are at least as well off on every pull. */
    FAVOURABLE,
    /** Some players are worse off on some pull, or lose progress. Needs explicit confirmation. */
    UNFAVOURABLE
}
