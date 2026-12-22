package org.opengacha.rewards;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.jspecify.annotations.Nullable;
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
