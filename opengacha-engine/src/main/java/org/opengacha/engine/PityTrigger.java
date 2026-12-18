package org.opengacha.engine;

/** Whether pity raised the rate of the tier that was hit. */
public enum PityTrigger {
    /** The tier was hit at its base rate. */
    NONE,
    /** Soft pity had raised the tier's rate. */
    SOFT,
    /** Hard pity made the tier (or better) certain. */
    HARD
}
