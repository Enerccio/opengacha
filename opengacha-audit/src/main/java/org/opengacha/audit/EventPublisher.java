package org.opengacha.audit;

import static org.opengacha.persistence.jooq.Tables.EVENT;
import static org.opengacha.persistence.jooq.Tables.EVENT_SINK;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.opengacha.persistence.TransactionRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Delivers recorded events to the sinks, each event at least once and in order.
 *
 * <p>Transactions do not commit in the order of their event IDs, so an ID can appear after higher
 * ones were read. {@link #sequence} therefore first gives committed events a position, one server
 * at a time; a sink only has to remember the last position it got. Events of one player keep the
 * order they happened in, because their transactions hold the player's lock.
 *
 * <p>Every server can run this. A sink is leased while it is being delivered to, without holding a
 * database connection.
 */
public final class EventPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(EventPublisher.class);
    private static final String LOCK = "opengacha:event-sequence";
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(5);

    private final TransactionRunner runner;
    private final Clock clock;
    private final Duration lease;

    /** @param lease how long one delivery may take before another server takes over; longer than any sink's timeout */
    public EventPublisher(TransactionRunner runner, Clock clock, Duration lease) {
        this.runner = Objects.requireNonNull(runner, "runner");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.lease = Objects.requireNonNull(lease, "lease");
    }

    /**
     * Gives committed events their position.
     *
     * @return how many events of each type got one; each event is counted once, on one server
     */
    public Map<String, Integer> sequence(int max) {
        return runner.inTransaction(dsl -> {
            Map<String, Integer> counts = new TreeMap<>();
            if (!Boolean.TRUE.equals(dsl.fetchValue("select pg_try_advisory_xact_lock(hashtext(?))", LOCK))) {
                return counts; // another server is doing it
            }
            dsl.fetch("""
                    with pending as materialized (
                        select event_id, nextval('event_position_seq') as position
                        from (select event_id from event where position is null order by event_id limit ?) oldest)
                    update event set position = pending.position from pending where event.event_id = pending.event_id
                    returning event.type
                    """, max).forEach(row -> counts.merge(row.get(0, String.class), 1, Integer::sum));
            return counts;
        });
    }

    /**
     * Delivers the next events to a sink. One that fails is tried again after a pause that doubles
     * each time; until then it gets nothing, so the order holds.
     *
     * @return how many positions it moved on; less than {@code max} means there is nothing more for now
     */
    public int deliver(EventSink sink, int max) {
        UUID id = UUID.randomUUID();
        Long position = runner.inTransaction(dsl -> {
            dsl.insertInto(EVENT_SINK) // a new sink starts with what happens from now on
                    .columns(EVENT_SINK.SINK, EVENT_SINK.POSITION, EVENT_SINK.FAILURES, EVENT_SINK.UPDATED_AT)
                    .select(DSL.select(DSL.val(sink.name()), DSL.coalesce(DSL.max(EVENT.POSITION), DSL.val(0L)), DSL.val(0), DSL.val(at(now())))
                            .from(EVENT))
                    .onConflictDoNothing().execute();
            return dsl.update(EVENT_SINK)
                    .set(EVENT_SINK.LEASE_ID, id)
                    .set(EVENT_SINK.LEASED_UNTIL, at(now().plus(lease)))
                    .where(EVENT_SINK.SINK.eq(sink.name()),
                            EVENT_SINK.LEASED_UNTIL.isNull().or(EVENT_SINK.LEASED_UNTIL.le(at(now()))),
                            EVENT_SINK.NEXT_ATTEMPT_AT.isNull().or(EVENT_SINK.NEXT_ATTEMPT_AT.le(at(now()))))
                    .returningResult(EVENT_SINK.POSITION)
                    .fetchOne(EVENT_SINK.POSITION);
        });
        if (position == null) {
            return 0; // leased by another server, or waiting after a failure
        }
        List<Event> events = List.of();
        try {
            events = runner.inTransaction(dsl -> dsl.selectFrom(EVENT).where(EVENT.POSITION.gt(position))
                    .orderBy(EVENT.POSITION).limit(max).fetch(EventLog::read));
            List<Event> wanted = events.stream().filter(event -> sink.accepts(event.type())).toList();
            if (!wanted.isEmpty()) {
                sink.deliver(wanted);
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            fail(sink, id, e);
            return 0;
        }
        long reached = events.isEmpty() ? position : Objects.requireNonNull(events.getLast().position());
        int kept = runner.inTransaction(dsl -> dsl.update(EVENT_SINK)
                .set(EVENT_SINK.POSITION, reached)
                .setNull(EVENT_SINK.LEASE_ID)
                .setNull(EVENT_SINK.LEASED_UNTIL)
                .set(EVENT_SINK.FAILURES, 0)
                .setNull(EVENT_SINK.NEXT_ATTEMPT_AT)
                .setNull(EVENT_SINK.LAST_ERROR)
                .set(EVENT_SINK.UPDATED_AT, at(now()))
                .where(EVENT_SINK.SINK.eq(sink.name()), EVENT_SINK.LEASE_ID.eq(id)).execute());
        return kept == 0 ? 0 : events.size(); // if the lease ran out, another server delivers them again
    }

    private void fail(EventSink sink, UUID id, Exception e) {
        runner.inTransaction(dsl -> {
            Integer failures = dsl.select(EVENT_SINK.FAILURES).from(EVENT_SINK)
                    .where(EVENT_SINK.SINK.eq(sink.name()), EVENT_SINK.LEASE_ID.eq(id)).forUpdate().fetchOne(EVENT_SINK.FAILURES);
            if (failures == null) {
                return null;
            }
            Duration pause = Duration.ofSeconds(1L << Math.min(failures, 20));
            pause = pause.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : pause;
            LOG.warn("Event sink {} failed {} times in a row; trying again in {}: {}", sink.name(), failures + 1, pause, e.toString());
            return dsl.update(EVENT_SINK)
                    .setNull(EVENT_SINK.LEASE_ID)
                    .setNull(EVENT_SINK.LEASED_UNTIL)
                    .set(EVENT_SINK.FAILURES, failures + 1)
                    .set(EVENT_SINK.NEXT_ATTEMPT_AT, at(now().plus(pause)))
                    .set(EVENT_SINK.LAST_ERROR, message(e))
                    .set(EVENT_SINK.UPDATED_AT, at(now()))
                    .where(EVENT_SINK.SINK.eq(sink.name())).execute();
        });
    }

    /**
     * Deletes events older than {@code retention} that every one of the sinks has. Audit events stay.
     *
     * @return how many were deleted
     */
    public int purge(List<String> sinks, Duration retention, int max) {
        return runner.inTransaction(dsl -> {
            Long delivered = null;
            if (!sinks.isEmpty()) {
                var rows = dsl.select(EVENT_SINK.POSITION).from(EVENT_SINK).where(EVENT_SINK.SINK.in(sinks)).fetch(EVENT_SINK.POSITION);
                if (rows.size() < sinks.size()) {
                    return 0; // one has not started yet
                }
                delivered = rows.stream().min(Long::compare).orElseThrow();
            }
            return dsl.deleteFrom(EVENT).where(EVENT.EVENT_ID.in(DSL.select(EVENT.EVENT_ID).from(EVENT)
                    .where(DSL.condition(EVENT.AUDIT).not(), EVENT.POSITION.isNotNull(), EVENT.OCCURRED_AT.lt(at(now().minus(retention))),
                            delivered == null ? DSL.noCondition() : EVENT.POSITION.le(delivered))
                    .orderBy(EVENT.OCCURRED_AT).limit(max))).execute();
        });
    }

    private Instant now() {
        return clock.instant();
    }

    private static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static @Nullable String message(Exception e) {
        String text = e.toString();
        return text.length() > 500 ? text.substring(0, 500) : text;
    }
}
