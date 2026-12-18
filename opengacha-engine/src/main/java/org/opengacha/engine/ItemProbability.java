package org.opengacha.engine;

import java.util.List;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;

/**
 * The probability that the next pull gives an item.
 *
 * @param featured whether the item is featured where it is picked
 * @param sources where the item can come from: {@code featured} and/or pool IDs. An item in several
 *     pools has one row with the summed probability.
 */
public record ItemProbability(
        ItemId item, CategoryId category, int rarity, boolean featured, List<String> sources, Fraction probability) {

    public ItemProbability {
        sources = List.copyOf(sources);
    }
}
