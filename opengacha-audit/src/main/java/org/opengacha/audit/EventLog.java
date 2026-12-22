package org.opengacha.audit;

import static org.opengacha.persistence.jooq.Tables.EVENT;
import static org.opengacha.persistence.jooq.Tables.EVENT_SINK;

import java.time.Instant;
import java.util.List;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.jooq.tables.records.EventRecord;

/** Reading the recorded events, for operators. */
public final class EventLog {

    /**
     * Which events to show; null for any.
     *
     * @param auditOnly only operators' changes
     * @param before only events with a lower ID, for the next page
     */
    public record Filter(@Nullable PlayerId player, @Nullable String type, @Nullable String actor, boolean auditOnly, @Nullable Long before) {
        public static final Filter ALL = new Filter(null, null, null, false, null);
    }

    /**
     * How a sink is doing.
     *
     * @param waiting events recorded but not delivered to it yet
     * @param oldestWaiting when the first of them happened
     */
    public record SinkStatus(String sink, long position, long waiting, @Nullable Instant oldestWaiting, int failures,
            @Nullable Instant nextAttempt, @Nullable String lastError) {}

    /** Newest first. */
    public List<Event> find(DSLContext dsl, Filter filter, int limit) {
        Condition condition = DSL.noCondition();
        if (filter.player() != null) {
            condition = condition.and(EVENT.PLAYER_ID.eq(filter.player().value()));
        }
        if (filter.type() != null) {
            condition = condition.and(EVENT.TYPE.eq(filter.type()));
        }
        if (filter.actor() != null) {
            condition = condition.and(EVENT.ACTOR.eq(filter.actor()));
        }
        if (filter.auditOnly()) {
            condition = condition.and(EVENT.AUDIT);
        }
        if (filter.before() != null) {
            condition = condition.and(EVENT.EVENT_ID.lt(filter.before()));
        }
        return dsl.selectFrom(EVENT).where(condition).orderBy(EVENT.EVENT_ID.desc()).limit(limit).fetch(EventLog::read);
    }

    public List<SinkStatus> sinks(DSLContext dsl) {
        return dsl.selectFrom(EVENT_SINK).orderBy(EVENT_SINK.SINK).fetch(row -> {
            var waiting = dsl.select(DSL.count(), DSL.min(EVENT.OCCURRED_AT)).from(EVENT)
                    .where(EVENT.POSITION.gt(row.getPosition()).or(EVENT.POSITION.isNull())).fetchSingle();
            return new SinkStatus(row.getSink(), row.getPosition(), waiting.value1(),
                    waiting.value2() == null ? null : waiting.value2().toInstant(), row.getFailures(),
                    row.getNextAttemptAt() == null ? null : row.getNextAttemptAt().toInstant(), row.getLastError());
        });
    }

    static Event read(EventRecord row) {
        return new Event(row.getEventId(), row.getPosition(), row.getType(), row.getPlayerId() == null ? null : new PlayerId(row.getPlayerId()),
                row.getRegionId() == null ? null : new RegionId(row.getRegionId()), row.getActor(), row.getAudit(), row.getRef(), row.getData(),
                row.getOccurredAt().toInstant());
    }
}
