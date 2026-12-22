package org.opengacha.admin;

import static org.opengacha.persistence.jooq.Tables.CURRENCY_LOT;
import static org.opengacha.persistence.jooq.Tables.GRANT_PROPOSAL;
import static org.opengacha.persistence.jooq.Tables.RATE_CHANGE;
import static org.opengacha.persistence.jooq.Tables.REFUND_EVENT;
import static org.opengacha.persistence.jooq.Tables.REWARD_DROP;
import static org.opengacha.persistence.jooq.Tables.STAFF_CHANGE;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jooq.DSLContext;

/** Work the background jobs should have done by now. If one keeps growing, its job is stuck or not running. */
public final class Backlog {

    /** How many entries of each kind are overdue. */
    public Map<String, Integer> overdue(DSLContext dsl, Instant now) {
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        Map<String, Integer> overdue = new LinkedHashMap<>();
        overdue.put("expired_lots", dsl.fetchCount(CURRENCY_LOT, CURRENCY_LOT.REMAINING.gt(0L), CURRENCY_LOT.EXPIRES_AT.le(at)));
        overdue.put("refunds", dsl.fetchCount(REFUND_EVENT, REFUND_EVENT.PROCESSED_AT.isNull(), REFUND_EVENT.NEXT_ATTEMPT_AT.le(at)));
        overdue.put("abandoned_drops", dsl.fetchCount(REWARD_DROP, REWARD_DROP.STATE.eq("OPEN"), REWARD_DROP.ABANDON_AT.le(at)));
        overdue.put("grant_proposals", dsl.fetchCount(GRANT_PROPOSAL, GRANT_PROPOSAL.STATE.eq("PROPOSED"),
                GRANT_PROPOSAL.PROPOSED_AT.le(at.minusDays(1)))); // nobody decided within a day
        overdue.put("rate_changes", dsl.fetchCount(RATE_CHANGE, RATE_CHANGE.STATE.eq("PROPOSED"), RATE_CHANGE.PROPOSED_AT.le(at.minusDays(1))));
        overdue.put("staff_changes", dsl.fetchCount(STAFF_CHANGE, STAFF_CHANGE.STATE.eq("PROPOSED"), STAFF_CHANGE.PROPOSED_AT.le(at.minusDays(1))));
        return overdue;
    }
}
