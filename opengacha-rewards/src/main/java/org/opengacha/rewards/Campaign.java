package org.opengacha.rewards;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.Actor;
import org.opengacha.config.CampaignDef;

/** A campaign with where it is in its life. */
public record Campaign(CampaignDef definition, State state, Actor author, @Nullable Actor approver, @Nullable Instant publishedAt,
        @Nullable Instant cancelledAt, @Nullable String cancelReason) {

    public enum State { DRAFT, APPROVED, PUBLISHED, CANCELLED }

    public String id() {
        return definition.id();
    }

    /** Whether it can be claimed at a time. */
    public boolean open(Instant now) {
        return state == State.PUBLISHED && (definition.from() == null || !now.isBefore(definition.from())) && now.isBefore(definition.until());
    }

    /** The grant one claim makes. The author asked for it and the approver agreed, whoever claims. */
    public GrantRequest grant(String sourceRef) {
        return new GrantRequest(definition.source(), new org.opengacha.common.id.SourceRef(sourceRef), GrantLine.of(definition.rewards()),
                author, approver, definition.reason(), definition.incidentRef());
    }
}
