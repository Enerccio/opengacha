package org.opengacha.engine.table;

import java.util.Objects;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;

/** A rate-up item. The featured share is split among the featured items by weight. */
public record FeaturedItem(ItemId item, CategoryId category, int weight) {

    public FeaturedItem {
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(category, "category");
        if (weight < 1) {
            throw new IllegalArgumentException("Weight of featured " + item + " must be positive, got: " + weight);
        }
    }

    /** A featured item with weight 1. */
    public static FeaturedItem of(ItemId item, CategoryId category) {
        return new FeaturedItem(item, category, 1);
    }
}
