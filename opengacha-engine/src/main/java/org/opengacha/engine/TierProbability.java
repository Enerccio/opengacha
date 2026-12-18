package org.opengacha.engine;

/** The probability that the next pull hits a tier. */
public record TierProbability(int rarity, Fraction probability) {}
