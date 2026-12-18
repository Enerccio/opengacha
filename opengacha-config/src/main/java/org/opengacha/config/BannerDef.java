package org.opengacha.config;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.Tag;
import org.opengacha.config.yaml.Location;

/**
 * A banner (design §14.4): a global base and per-region overlays.
 *
 * @param tags the banner's own tags; reward rules see these plus its type's tags
 * @param overlays by region code
 */
public record BannerDef(
        BannerId id,
        BannerTypeId type,
        Set<Tag> tags,
        VersionRef rateTable,
        ScheduleTime start,
        ScheduleTime end,
        Map<String, Overlay> overlays,
        Location location) {

    /** What one region changes; null fields keep the base. */
    public record Overlay(
            @Nullable Boolean enabled,
            @Nullable ScheduleTime start,
            @Nullable ScheduleTime end,
            @Nullable VersionRef rateTable) {}

    /** The banner as one region sees it. */
    public record Effective(boolean enabled, ScheduleTime start, ScheduleTime end, VersionRef rateTable) {}

    public BannerDef {
        tags = Set.copyOf(new LinkedHashSet<>(tags));
        overlays = Map.copyOf(new TreeMap<>(overlays));
    }

    public Effective in(String region) {
        Overlay overlay = overlays.get(region);
        if (overlay == null) {
            return new Effective(true, start, end, rateTable);
        }
        return new Effective(
                overlay.enabled() == null || overlay.enabled(),
                overlay.start() == null ? start : overlay.start(),
                overlay.end() == null ? end : overlay.end(),
                overlay.rateTable() == null ? rateTable : overlay.rateTable());
    }

    /** The banner without its location, for comparing definitions. */
    public BannerDef withoutLocation() {
        return new BannerDef(id, type, tags, rateTable, start, end, overlays, Location.NONE);
    }
}
