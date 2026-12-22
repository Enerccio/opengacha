package org.opengacha.audit;

import static org.opengacha.persistence.jooq.Tables.EVENT;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.value.Amount;
import org.opengacha.persistence.jooq.tables.records.EventRecord;
import org.opengacha.persistence.PlayerTransaction;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records what happened, in the transaction that did it: the event exists if and only if the
 * change does. {@link EventPublisher} delivers it afterwards.
 *
 * <pre>{@code
 * Events.of(clock, "mail_claimed").player(tx).ref(mailId).with("grant_id", grantId).record(tx.dsl());
 * }</pre>
 *
 * <p>Events leave the server, so they carry IDs and amounts but no names or other personal data.
 */
public final class Events {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Instant at;
    private final String type;
    private final Map<String, Object> data = new LinkedHashMap<>();
    private @Nullable PlayerId player;
    private @Nullable RegionId region;
    private @Nullable Actor actor;
    private @Nullable String ref;
    private boolean audit;

    private Events(Instant at, String type) {
        this.at = at;
        this.type = type;
    }

    /** @param type what happened, in the past tense, such as {@code pulls_made} */
    public static Events of(Clock clock, String type) {
        return of(clock.instant(), type);
    }

    public static Events of(Instant at, String type) {
        return new Events(Objects.requireNonNull(at, "at"), Objects.requireNonNull(type, "type"));
    }

    public Events player(PlayerTransaction tx) {
        return player(tx.playerId());
    }

    public Events player(PlayerId player) {
        this.player = player;
        this.region = player.region();
        return this;
    }

    public Events region(RegionId region) {
        this.region = region;
        return this;
    }

    /** Who or what did it, if it was not simply the player. */
    public Events by(@Nullable Actor actor) {
        this.actor = actor;
        return this;
    }

    /** Marks it as an operator's change, to be kept for good. */
    public Events audit(Actor actor) {
        this.actor = Objects.requireNonNull(actor, "actor");
        this.audit = true;
        return this;
    }

    /** What it is about, such as the batch, the mail or the rate table version. */
    public Events ref(Object ref) {
        this.ref = ref.toString();
        return this;
    }

    /** Adds a detail; null is left out. IDs are written as text, amounts as numbers. */
    public Events with(String name, @Nullable Object value) {
        if (value != null) {
            data.put(name, plain(value));
        }
        return this;
    }

    public void record(DSLContext dsl) {
        row(dsl).insert();
    }

    /** Records several at once, in this order. */
    public static void record(DSLContext dsl, List<Events> events) {
        dsl.batchInsert(events.stream().map(event -> event.row(dsl)).toList()).execute();
    }

    private EventRecord row(DSLContext dsl) {
        EventRecord row = dsl.newRecord(EVENT);
        row.setType(type);
        row.setPlayerId(player == null ? null : player.value());
        row.setRegionId(region == null ? null : (short) region.value());
        row.setActor(actor == null ? null : actor.id());
        row.setAudit(audit);
        row.setRef(ref);
        row.setData(JSON.writeValueAsString(data));
        row.setOccurredAt(OffsetDateTime.ofInstant(at, ZoneOffset.UTC));
        return row;
    }

    private static Object plain(Object value) {
        return switch (value) {
            case Amount amount -> amount.value();
            case Number number -> number;
            case Boolean flag -> flag;
            case Enum<?> constant -> constant.name().toLowerCase(java.util.Locale.ROOT);
            case Map<?, ?> map -> {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((key, entry) -> {
                    if (entry != null) {
                        copy.put(key.toString(), plain(entry));
                    }
                });
                yield copy;
            }
            case Collection<?> values -> List.copyOf(values.stream().map(Events::plain).toList());
            default -> value.toString();
        };
    }

    /** A map that leaves out nulls, for lists of details: name, value, name, value … */
    public static Map<String, Object> map(@Nullable Object... namesAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            Object value = namesAndValues[i + 1];
            if (value != null) {
                map.put(String.valueOf(namesAndValues[i]), value);
            }
        }
        return map;
    }
}
