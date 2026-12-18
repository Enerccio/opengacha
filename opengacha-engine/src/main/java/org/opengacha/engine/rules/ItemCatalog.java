package org.opengacha.engine.rules;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.Tag;

/** The catalog facts reward rules may read about an item. Never account data. */
@FunctionalInterface
public interface ItemCatalog {

    /** A catalog where no item has tags. */
    ItemCatalog NONE = item -> Set.of();

    Set<Tag> tags(ItemId item);

    static ItemCatalog of(Map<ItemId, Set<Tag>> tags) {
        Map<ItemId, Set<Tag>> copy = new HashMap<>();
        tags.forEach((item, itemTags) -> copy.put(item, Set.copyOf(itemTags)));
        return item -> copy.getOrDefault(item, Set.of());
    }
}
