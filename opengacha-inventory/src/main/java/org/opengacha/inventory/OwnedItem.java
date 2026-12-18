package org.opengacha.inventory;

import java.time.Instant;
import org.opengacha.common.id.ItemId;

/** An item in a player's inventory. */
public record OwnedItem(ItemId item, String category, int rarity, int copies, Instant firstAcquiredAt) {}
