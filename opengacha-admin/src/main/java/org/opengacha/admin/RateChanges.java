package org.opengacha.admin;

import static org.opengacha.persistence.jooq.Tables.RATE_CHANGE;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.catalog.Banners;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.config.VersionRef;
import org.opengacha.persistence.jooq.tables.records.RateChangeRecord;

/** Gives a published banner other rates: one admin asks, a second one approves, and then it takes effect. */
public final class RateChanges {

    private final Clock clock;
    private final RandomSource random;
    private final Banners banners;

    public RateChanges(Clock clock, RandomSource random, Banners banners) {
        this.clock = clock;
        this.random = random;
        this.banners = banners;
    }

    /**
     * Asks for the change. Refused now if it could not be made even with a second person.
     *
     * @param effectiveFrom when the new rates start; null for as soon as it is approved
     */
    public RateChange propose(DSLContext dsl, BannerId banner, RegionId region, VersionRef table, @Nullable Instant effectiveFrom, String reason,
            Actor admin) {
        if (reason.isBlank()) {
            throw new DomainException(new DomainError.Validation("reason", "is required"));
        }
        banners.unfavourable(dsl, banner, region, table, effectiveFrom);
        RateChangeRecord row = dsl.newRecord(RATE_CHANGE);
        row.setChangeId(UuidV7.next(clock, random));
        row.setBannerId(banner.value());
        row.setRegionId((short) region.value());
        row.setRateTableId(table.id());
        row.setRateTableVersion(table.version());
        row.setEffectiveFrom(effectiveFrom == null ? null : at(effectiveFrom));
        row.setReason(reason.strip());
        row.setState(Proposal.State.PROPOSED.name());
        row.setProposedBy(admin.id());
        row.setProposedAt(at(clock.instant()));
        row.insert();
        event(dsl, row, admin);
        return read(dsl, row);
    }

    /**
     * Approves a change and binds the banner to the new rates.
     *
     * @param confirmation why rates that are worse for players are accepted; needed only for those
     */
    public RateChange approve(DSLContext dsl, UUID id, Actor approver, @Nullable String confirmation) {
        RateChangeRecord row = open(dsl, id);
        if (row.getProposedBy().equals(approver.id())) {
            throw new DomainException(new DomainError.Forbidden("You proposed this yourself; a second person must approve it"));
        }
        row.setBindingId(banners.rebind(dsl, new BannerId(row.getBannerId()), new RegionId(row.getRegionId()),
                new VersionRef(row.getRateTableId(), row.getRateTableVersion()), instant(row.getEffectiveFrom()),
                new Actor(row.getProposedBy()), approver, row.getReason(), confirmation));
        return decide(dsl, row, Proposal.State.APPROVED, approver, confirmation);
    }

    /** Turns a change down. The person who asked for it may do this too, to take it back. */
    public RateChange reject(DSLContext dsl, UUID id, Actor actor, @Nullable String reason) {
        return decide(dsl, open(dsl, id), Proposal.State.REJECTED, actor, reason);
    }

    /** The open changes, oldest first. */
    public List<RateChange> open(DSLContext dsl) {
        return dsl.selectFrom(RATE_CHANGE).where(RATE_CHANGE.STATE.eq(Proposal.State.PROPOSED.name())).orderBy(RATE_CHANGE.PROPOSED_AT).fetch()
                .stream().map(row -> read(dsl, row)).toList();
    }

    /** All changes, newest first. */
    public List<RateChange> all(DSLContext dsl, int limit) {
        return dsl.selectFrom(RATE_CHANGE).orderBy(RATE_CHANGE.PROPOSED_AT.desc()).limit(limit).fetch().stream().map(row -> read(dsl, row)).toList();
    }

    private RateChange decide(DSLContext dsl, RateChangeRecord row, Proposal.State state, Actor actor, @Nullable String reason) {
        row.setState(state.name());
        row.setDecidedBy(actor.id());
        row.setDecidedAt(at(clock.instant()));
        row.setDecisionReason(reason == null || reason.isBlank() ? null : reason.strip());
        row.update();
        event(dsl, row, actor);
        return read(dsl, row);
    }

    private void event(DSLContext dsl, RateChangeRecord row, Actor actor) {
        Events.of(clock, "rate_change_changed").region(new RegionId(row.getRegionId())).audit(actor).ref(row.getChangeId())
                .with("state", Proposal.State.valueOf(row.getState())).with("banner", row.getBannerId()).with("rate_table", row.getRateTableId())
                .with("rate_table_version", row.getRateTableVersion()).record(dsl);
    }

    private static RateChangeRecord open(DSLContext dsl, UUID id) {
        RateChangeRecord row = dsl.selectFrom(RATE_CHANGE).where(RATE_CHANGE.CHANGE_ID.eq(id)).forUpdate().fetchOne();
        if (row == null) {
            throw new DomainException(new DomainError.NotFound("Rate change", id.toString()));
        }
        if (!row.getState().equals(Proposal.State.PROPOSED.name())) {
            throw new DomainException(new DomainError.Conflict("This change was already " + row.getState().toLowerCase(java.util.Locale.ROOT)
                    + " by " + row.getDecidedBy()));
        }
        return row;
    }

    private RateChange read(DSLContext dsl, RateChangeRecord row) {
        BannerId banner = new BannerId(row.getBannerId());
        VersionRef table = new VersionRef(row.getRateTableId(), row.getRateTableVersion());
        List<String> unfavourable = List.of();
        if (row.getState().equals(Proposal.State.PROPOSED.name())) {
            Instant from = instant(row.getEffectiveFrom()); // one whose time has passed is compared with today's rates
            unfavourable = banners.unfavourable(dsl, banner, new RegionId(row.getRegionId()), table, from == null || from.isBefore(clock.instant()) ? null : from);
        }
        String region = dsl.select(REGION.CODE).from(REGION).where(REGION.REGION_ID.eq(row.getRegionId())).fetchSingle(REGION.CODE);
        return new RateChange(row.getChangeId(), banner, region, table, instant(row.getEffectiveFrom()), row.getReason(),
                Proposal.State.valueOf(row.getState()), row.getProposedBy(), row.getProposedAt().toInstant(), row.getDecidedBy(),
                instant(row.getDecidedAt()), row.getDecisionReason(), unfavourable);
    }

    private static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static @Nullable Instant instant(@Nullable OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }
}
