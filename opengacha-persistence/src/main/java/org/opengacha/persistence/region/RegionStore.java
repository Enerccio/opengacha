package org.opengacha.persistence.region;

import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jooq.DSLContext;
import org.opengacha.common.id.RegionId;

/** Reads and synchronizes the {@code region} table. */
public final class RegionStore {

    private final Clock clock;

    public RegionStore(Clock clock) {
        this.clock = clock;
    }

    /** All regions in the database, ordered by ID. */
    public List<Region> findAll(DSLContext dsl) {
        return dsl.selectFrom(REGION)
                .orderBy(REGION.REGION_ID)
                .fetch(row -> new Region(
                        new RegionId(row.getRegionId()),
                        row.getCode(),
                        ZoneId.of(row.getTimezone()),
                        row.getDailyReset()));
    }

    /**
     * Makes the database match the configured regions: new regions are inserted, and a changed
     * timezone or daily reset is updated.
     *
     * <p>A region's ID and code identify it forever, because player IDs embed the region ID. So
     * this refuses to change the code of an existing ID, or to move a code to another ID. Regions
     * that are in the database but no longer configured are left alone.
     *
     * @throws IllegalStateException if the configuration contradicts itself or the database
     */
    public void synchronize(DSLContext dsl, Collection<Region> configured) {
        requireUnique(configured);

        Map<RegionId, Region> existingById = new HashMap<>();
        Map<String, Region> existingByCode = new HashMap<>();
        for (Region region : findAll(dsl)) {
            existingById.put(region.id(), region);
            existingByCode.put(region.code(), region);
        }

        for (Region region : configured) {
            Region sameId = existingById.get(region.id());
            Region sameCode = existingByCode.get(region.code());
            if (sameId != null && !sameId.code().equals(region.code())) {
                throw new IllegalStateException("Region " + region.id() + " is '" + sameId.code()
                        + "' in the database but '" + region.code() + "' in the configuration."
                        + " A region's code cannot change.");
            }
            if (sameCode != null && !sameCode.id().equals(region.id())) {
                throw new IllegalStateException("Region '" + region.code() + "' has ID " + sameCode.id()
                        + " in the database but ID " + region.id() + " in the configuration."
                        + " A region's ID cannot change.");
            }
            if (sameId == null) {
                insert(dsl, region);
            } else if (!sameId.equals(region)) {
                update(dsl, region);
            }
        }
    }

    private void insert(DSLContext dsl, Region region) {
        dsl.insertInto(REGION)
                .set(REGION.REGION_ID, (short) region.id().value())
                .set(REGION.CODE, region.code())
                .set(REGION.TIMEZONE, region.timezone().getId())
                .set(REGION.DAILY_RESET, region.dailyReset())
                .set(REGION.CREATED_AT, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .execute();
    }

    private static void update(DSLContext dsl, Region region) {
        dsl.update(REGION)
                .set(REGION.TIMEZONE, region.timezone().getId())
                .set(REGION.DAILY_RESET, region.dailyReset())
                .where(REGION.REGION_ID.eq((short) region.id().value()))
                .execute();
    }

    private static void requireUnique(Collection<Region> regions) {
        Set<RegionId> ids = new HashSet<>();
        Set<String> codes = new HashSet<>();
        for (Region region : regions) {
            if (!ids.add(region.id())) {
                throw new IllegalStateException("Region ID " + region.id() + " is configured more than once");
            }
            if (!codes.add(region.code())) {
                throw new IllegalStateException("Region code '" + region.code() + "' is configured more than once");
            }
        }
    }
}
