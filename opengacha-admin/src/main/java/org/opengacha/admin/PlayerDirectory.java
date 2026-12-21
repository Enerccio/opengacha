package org.opengacha.admin;

import static org.opengacha.persistence.jooq.Tables.PLAYER;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.util.List;
import org.jooq.DSLContext;
import org.jooq.Record5;
import org.opengacha.common.id.PlayerId;

/** Finding players for the admin console. Read-only. */
public final class PlayerDirectory {

    /** The newest players, across regions. */
    public List<PlayerSummary> newest(DSLContext dsl, int limit) {
        return dsl.select(PLAYER.PLAYER_ID, REGION.CODE, PLAYER.ACCOUNT_CLASS, PLAYER.DISPLAY_NAME, PLAYER.CREATED_AT)
                .from(PLAYER).join(REGION).on(REGION.REGION_ID.eq(PLAYER.REGION_ID))
                .orderBy(PLAYER.CREATED_AT.desc(), PLAYER.PLAYER_ID.desc())
                .limit(limit)
                .fetch(PlayerDirectory::summary);
    }

    /** Players whose ID or display name contains the text, case ignored. */
    public List<PlayerSummary> search(DSLContext dsl, String text, int limit) {
        String pattern = "%" + text.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return dsl.select(PLAYER.PLAYER_ID, REGION.CODE, PLAYER.ACCOUNT_CLASS, PLAYER.DISPLAY_NAME, PLAYER.CREATED_AT)
                .from(PLAYER).join(REGION).on(REGION.REGION_ID.eq(PLAYER.REGION_ID))
                .where(PLAYER.PLAYER_ID.cast(String.class).like(pattern).or(PLAYER.DISPLAY_NAME.likeIgnoreCase(pattern)))
                .orderBy(PLAYER.CREATED_AT.desc(), PLAYER.PLAYER_ID.desc())
                .limit(limit)
                .fetch(PlayerDirectory::summary);
    }

    private static PlayerSummary summary(Record5<Long, String, String, String, java.time.OffsetDateTime> row) {
        return new PlayerSummary(new PlayerId(row.value1()), row.value2(), row.value3(), row.value4(), row.value5().toInstant());
    }
}
