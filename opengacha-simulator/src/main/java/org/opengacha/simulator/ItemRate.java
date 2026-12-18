package org.opengacha.simulator;

import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;

/** An item's long-run share of pulls. */
public record ItemRate(ItemId item, CategoryId category, int rarity, boolean featured, double rate) {}
