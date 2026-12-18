package org.opengacha.catalog;

import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.VersionRef;
import org.opengacha.engine.rules.ItemCatalog;

/**
 * A published rate table version, loaded from its snapshot with the content hash verified.
 *
 * @param catalog the item tags as they were when the version was published
 */
public record PublishedTable(VersionRef ref, ConfiguredTable table, ItemCatalog catalog) {

    public String hash() {
        return table.hash();
    }
}
