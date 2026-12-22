package org.opengacha.promo;

import java.time.Instant;
import java.util.List;
import org.opengacha.rewards.GrantLine;

/** A code a player redeemed, and what it gave. */
public record Redemption(long id, String campaign, List<GrantLine> rewards, Instant redeemedAt) {}
