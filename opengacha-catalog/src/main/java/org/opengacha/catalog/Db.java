package org.opengacha.catalog;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;

/** Small helpers shared by the catalog stores. */
final class Db {

    private Db() {}

    static OffsetDateTime now(Clock clock) {
        return at(clock.instant());
    }

    static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static @Nullable OffsetDateTime atOrNull(@Nullable Instant instant) {
        return instant == null ? null : at(instant);
    }

    static String[] sorted(Collection<?> values) {
        return values.stream().map(Object::toString).sorted().toArray(String[]::new);
    }

    static <T> Set<T> set(String[] values, Function<String, T> parse) {
        return Set.copyOf(Arrays.stream(values).map(parse).toList());
    }

    static DomainException conflict(String message) {
        return new DomainException(new DomainError.Conflict(message));
    }

    static DomainException conflict(String summary, List<String> problems) {
        return conflict(summary + ":\n - " + String.join("\n - ", problems));
    }

    static DomainException notFound(String entity, Object id) {
        return new DomainException(new DomainError.NotFound(entity, String.valueOf(id)));
    }

    static DomainException forbidden(String message) {
        return new DomainException(new DomainError.Forbidden(message));
    }

    /** Records an approval, a rejection (back to DRAFT) or a publication. */
    static void changed(DSLContext dsl, Clock clock, String kind, Object ref, String state, Actor actor) {
        Events.of(clock, "catalog_changed").audit(actor).ref(ref).with("kind", kind).with("state", VersionState.valueOf(state)).record(dsl);
    }

    static String requireReason(@Nullable String reason, String what) {
        if (reason == null || reason.isBlank()) {
            throw new DomainException(new DomainError.Validation("reason", what + " needs a reason"));
        }
        return reason.strip();
    }
}
