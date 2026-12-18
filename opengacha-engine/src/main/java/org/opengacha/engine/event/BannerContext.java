package org.opengacha.engine.event;

import java.util.Objects;
import java.util.Set;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.Tag;

/** The banner a pull was made on, as reward rules see it. */
public record BannerContext(BannerId banner, Set<Tag> tags) {

    public BannerContext {
        Objects.requireNonNull(banner, "banner");
        tags = Set.copyOf(tags);
    }
}
