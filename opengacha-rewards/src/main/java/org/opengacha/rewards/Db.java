package org.opengacha.rewards;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.config.RewardLineDef;
import tools.jackson.databind.json.JsonMapper;

/** Small helpers of this module. */
final class Db {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Db() {}

    static OffsetDateTime now(Clock clock) {
        return at(clock.instant());
    }

    static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static @Nullable Instant instant(@Nullable OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }

    static String write(List<GrantLine> lines) {
        return JSON.writeValueAsString(RewardLineDef.json(GrantLine.definitions(lines)));
    }

    /** The lines as an event shows them. */
    static List<Map<String, Object>> items(List<GrantLine> lines) {
        return lines.stream().map(line -> switch (line) {
            case GrantLine.Currency c -> Events.map("currency", c.currency(), "amount", c.amount());
            case GrantLine.Item i -> Events.map("item", i.item(), "amount", i.copies());
        }).toList();
    }

    static List<GrantLine> read(String lines) {
        return GrantLine.of(RewardLineDef.parse(JSON.readTree(lines)));
    }

    static DomainException conflict(String message) {
        return new DomainException(new DomainError.Conflict(message));
    }

    static DomainException forbidden(String message) {
        return new DomainException(new DomainError.Forbidden(message));
    }

    static DomainException notFound(String entity, Object id) {
        return new DomainException(new DomainError.NotFound(entity, String.valueOf(id)));
    }

    static DomainException invalid(String field, String message) {
        return new DomainException(new DomainError.Validation(field, message));
    }
}
