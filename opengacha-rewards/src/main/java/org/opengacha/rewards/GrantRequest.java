package org.opengacha.rewards;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.SourceRef;

/**
 * A grant from a grant source (design §11.4).
 *
 * @param source the grant source ID, such as {@code mail} or {@code service:quest-server}
 * @param sourceRef what the grant is for: the mail, the promo code redemption, the service's
 *     request ID. With the player and the source it makes the grant idempotent.
 * @param actor who or what triggered it
 * @param approvedBy the second person, for grants above a source's approval threshold
 */
public record GrantRequest(
        String source,
        SourceRef sourceRef,
        List<GrantLine> lines,
        Actor actor,
        @Nullable Actor approvedBy,
        @Nullable String reason,
        @Nullable String ticketRef) {

    public GrantRequest {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(sourceRef, "sourceRef");
        Objects.requireNonNull(actor, "actor");
        lines = List.copyOf(lines);
    }

    public static GrantRequest of(String source, String sourceRef, Actor actor, GrantLine... lines) {
        return new GrantRequest(source, new SourceRef(sourceRef), List.of(lines), actor, null, null, null);
    }

    public GrantRequest because(String reason, @Nullable String ticketRef) {
        return new GrantRequest(source, sourceRef, lines, actor, approvedBy, reason, ticketRef);
    }

    public GrantRequest approvedBy(Actor approver) {
        return new GrantRequest(source, sourceRef, lines, actor, approver, reason, ticketRef);
    }
}
