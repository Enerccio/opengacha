package org.opengacha.catalog;

import static org.opengacha.persistence.jooq.Tables.BANNER_OVERLAY;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.Tag;
import org.opengacha.config.BannerDef;
import org.opengacha.config.ScheduleTime;
import org.opengacha.config.VersionRef;
import org.opengacha.config.yaml.Location;
import org.opengacha.persistence.jooq.tables.records.BannerOverlayRecord;
import org.opengacha.persistence.jooq.tables.records.BannerRecord;

/** Converts banner definitions to and from their rows. */
final class BannerRows {

    private BannerRows() {}

    static BannerDef definition(DSLContext dsl, BannerRecord row) {
        List<BannerOverlayRecord> overlayRows = dsl.selectFrom(BANNER_OVERLAY)
                .where(BANNER_OVERLAY.BANNER_ID.eq(row.getBannerId()))
                .fetch();
        Map<String, BannerDef.Overlay> overlays = new HashMap<>();
        for (BannerOverlayRecord overlay : overlayRows) {
            overlays.put(overlay.getRegionCode(), new BannerDef.Overlay(
                    overlay.getEnabled(),
                    time(overlay.getStartAt(), overlay.getStartLocal()),
                    time(overlay.getEndAt(), overlay.getEndLocal()),
                    overlay.getRateTableId() == null ? null
                            : new VersionRef(overlay.getRateTableId(), overlay.getRateTableVersion())));
        }
        return new BannerDef(
                new BannerId(row.getBannerId()),
                new BannerTypeId(row.getBannerTypeId()),
                Db.set(row.getTags(), Tag::new),
                new VersionRef(row.getRateTableId(), row.getRateTableVersion()),
                time(row.getStartAt(), row.getStartLocal()),
                time(row.getEndAt(), row.getEndLocal()),
                overlays,
                Location.NONE);
    }

    /** Writes the definition's columns into {@code row} (not stored yet). */
    static void fill(BannerRecord row, BannerDef def) {
        row.setBannerId(def.id().value());
        row.setBannerTypeId(def.type().value());
        row.setTags(Db.sorted(def.tags()));
        row.setRateTableId(def.rateTable().id());
        row.setRateTableVersion(def.rateTable().version());
        row.setStartAt(instant(def.start()));
        row.setStartLocal(local(def.start()));
        row.setEndAt(instant(def.end()));
        row.setEndLocal(local(def.end()));
    }

    static void insertOverlays(DSLContext dsl, BannerDef def) {
        def.overlays().forEach((region, overlay) -> dsl.insertInto(BANNER_OVERLAY)
                .set(BANNER_OVERLAY.BANNER_ID, def.id().value())
                .set(BANNER_OVERLAY.REGION_CODE, region)
                .set(BANNER_OVERLAY.ENABLED, overlay.enabled())
                .set(BANNER_OVERLAY.START_AT, instant(overlay.start()))
                .set(BANNER_OVERLAY.START_LOCAL, local(overlay.start()))
                .set(BANNER_OVERLAY.END_AT, instant(overlay.end()))
                .set(BANNER_OVERLAY.END_LOCAL, local(overlay.end()))
                .set(BANNER_OVERLAY.RATE_TABLE_ID, overlay.rateTable() == null ? null : overlay.rateTable().id())
                .set(BANNER_OVERLAY.RATE_TABLE_VERSION, overlay.rateTable() == null ? null : overlay.rateTable().version())
                .execute());
    }

    private static @Nullable ScheduleTime time(@Nullable OffsetDateTime at, @Nullable LocalDateTime local) {
        if (at != null) {
            return new ScheduleTime.At(at.toInstant());
        }
        return local == null ? null : new ScheduleTime.Local(local);
    }

    private static @Nullable OffsetDateTime instant(@Nullable ScheduleTime time) {
        return time instanceof ScheduleTime.At(var instant) ? Db.at(instant) : null;
    }

    private static @Nullable LocalDateTime local(@Nullable ScheduleTime time) {
        return time instanceof ScheduleTime.Local(var local) ? local : null;
    }
}
