package org.opengacha.engine.run;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.engine.event.BannerContext;
import org.opengacha.engine.rules.ItemCatalog;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.table.RateTable;

/** Everything fixed about pulling on one banner: its rate table, its reward rules, and the catalog view. */
public record PullSetup(BannerContext banner, RateTable table, @Nullable RewardRuleSet rules, ItemCatalog catalog) {

    public PullSetup {
        Objects.requireNonNull(banner, "banner");
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(catalog, "catalog");
    }
}
