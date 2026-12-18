package org.opengacha.config;

import java.util.Set;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.Tag;
import org.opengacha.config.yaml.Location;

/** A banner type (design §7.3): the pity pool its banners share, and its tags. */
public record BannerTypeDef(BannerTypeId id, PityPoolId pityPool, Set<Tag> tags, Location location) {

    public BannerTypeDef {
        tags = Set.copyOf(tags);
    }
}
