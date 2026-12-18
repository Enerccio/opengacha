package org.opengacha.config;

import java.util.Set;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.Tag;
import org.opengacha.config.yaml.Location;

/** An item as configured: its category, rarity and tags. */
public record ItemDef(ItemId id, CategoryId category, int rarity, Set<Tag> tags, Location location) {

    public ItemDef {
        tags = Set.copyOf(tags);
    }
}
