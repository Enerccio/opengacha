package org.opengacha.config;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.yaml.Location;
import org.opengacha.engine.rules.RewardRuleSet;
import org.opengacha.engine.table.RateTable;

/**
 * A rate table version with the reward rule set it pins, and its content hash, which covers both
 * and every secondary table they roll.
 */
public record ConfiguredTable(
        RateTable table, @Nullable RewardRuleSet rules, LongRunRates longRunRates, String hash, Location location) {

    public ConfiguredTable {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(longRunRates, "longRunRates");
        Objects.requireNonNull(hash, "hash");
        Objects.requireNonNull(location, "location");
    }

    public VersionRef ref() {
        return new VersionRef(table.id().value(), table.version());
    }
}
