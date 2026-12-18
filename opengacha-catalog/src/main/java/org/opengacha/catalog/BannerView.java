package org.opengacha.catalog;

import java.time.Instant;
import java.util.Set;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.id.Tag;
import org.opengacha.engine.event.BannerContext;

/**
 * A published banner as one region sees it at one moment: what the pull transaction needs.
 *
 * @param tags the banner's own tags and its type's
 * @param bindingId the rate binding in effect, recorded on every pull
 */
public record BannerView(
        BannerId banner,
        BannerTypeId type,
        PityPoolId pityPool,
        Set<Tag> tags,
        RegionId region,
        BannerStatus status,
        boolean paused,
        Instant startsAt,
        Instant endsAt,
        long bindingId,
        PublishedTable rates) {

    public BannerView {
        tags = Set.copyOf(tags);
    }

    /** True if players can pull now: live and not paused. */
    public boolean available() {
        return status == BannerStatus.LIVE && !paused;
    }

    public BannerContext context() {
        return new BannerContext(banner, tags);
    }
}
