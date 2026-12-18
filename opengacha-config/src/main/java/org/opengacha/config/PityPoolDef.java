package org.opengacha.config;

import java.util.Set;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.Tag;
import org.opengacha.config.yaml.Location;

/** A pity pool: the counters its rate tables may use, and tags for grouping. */
public record PityPoolDef(PityPoolId id, Set<Tag> tags, Set<CounterKey> counters, Location location) {

    public PityPoolDef {
        tags = Set.copyOf(tags);
        counters = Set.copyOf(counters);
    }
}
