package org.opengacha.rewards;

import static org.opengacha.persistence.jooq.Tables.CAMPAIGN;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.Account;
import org.opengacha.audit.Events;
import org.opengacha.common.id.Actor;
import org.opengacha.config.CampaignDef;
import org.opengacha.config.CampaignDef.Kind;
import org.opengacha.persistence.jooq.tables.records.CampaignRecord;
import org.opengacha.rewards.Campaign.State;

/**
 * The life of mail and promo campaigns (design §11.7, §11.9): imported as a DRAFT, APPROVED by a
 * second person, PUBLISHED and frozen, and CANCELLED at once if something is wrong. What a
 * campaign gives is checked against its grant source when it is approved and published, so a
 * claim does not fail because of the campaign.
 */
public final class Campaigns {

    private final Clock clock;
    private final Grants grants;

    public Campaigns(Clock clock, Grants grants) {
        this.clock = clock;
        this.grants = grants;
    }

    public Campaign campaign(DSLContext dsl, Kind kind, String id) {
        return read(row(dsl, kind, id));
    }

    /** All of a kind, newest first. */
    public List<Campaign> all(DSLContext dsl, Kind kind) {
        return dsl.selectFrom(CAMPAIGN).where(CAMPAIGN.KIND.eq(kind.name()))
                .orderBy(CAMPAIGN.AUTHORED_AT.desc(), CAMPAIGN.CAMPAIGN_ID).fetch(Campaigns::read);
    }

    /** Approves a draft. The approver must not be its author. */
    public void approve(DSLContext dsl, Kind kind, String id, Actor approver) {
        CampaignRecord row = row(dsl, kind, id);
        require(row, State.DRAFT, "approved");
        if (row.getAuthoredBy().equals(approver.id())) {
            throw Db.forbidden(name(row) + " was authored by " + approver + ", who cannot also approve it");
        }
        row.setState(State.APPROVED.name());
        row.setApprovedBy(approver.id());
        row.setApprovedAt(Db.now(clock));
        check(dsl, read(row));
        row.store();
        record(dsl, row, approver);
    }

    /** Sends an approved campaign back to draft. */
    public void reject(DSLContext dsl, Kind kind, String id, Actor actor) {
        CampaignRecord row = row(dsl, kind, id);
        require(row, State.APPROVED, "rejected");
        row.setState(State.DRAFT.name());
        row.setApprovedBy(null);
        row.setApprovedAt(null);
        row.store();
        record(dsl, row, actor);
    }

    /** Publishes an approved campaign: players can claim it from its start on. */
    public void publish(DSLContext dsl, Kind kind, String id, Actor publisher) {
        CampaignRecord row = row(dsl, kind, id);
        require(row, State.APPROVED, "published");
        Campaign campaign = read(row);
        check(dsl, campaign);
        if (!campaign.definition().until().isAfter(clock.instant())) {
            throw Db.conflict(name(row) + " is already over");
        }
        if (row.getSharedCode() != null) {
            String other = dsl.select(CAMPAIGN.CAMPAIGN_ID).from(CAMPAIGN)
                    .where(CAMPAIGN.SHARED_CODE.eq(row.getSharedCode()), CAMPAIGN.STATE.eq(State.PUBLISHED.name()))
                    .fetchOne(CAMPAIGN.CAMPAIGN_ID);
            if (other != null) {
                throw Db.conflict("Campaign " + other + " already uses this code; cancel it first");
            }
        }
        row.setState(State.PUBLISHED.name());
        row.setPublishedBy(publisher.id());
        row.setPublishedAt(Db.now(clock));
        row.store();
        record(dsl, row, publisher);
    }

    /** Ends a published campaign now. What players already claimed is theirs. */
    public void cancel(DSLContext dsl, Kind kind, String id, Actor actor, @Nullable String reason) {
        if (reason == null || reason.isBlank()) {
            throw Db.invalid("reason", "Cancelling a campaign needs a reason");
        }
        CampaignRecord row = row(dsl, kind, id);
        require(row, State.PUBLISHED, "cancelled");
        row.setState(State.CANCELLED.name());
        row.setCancelledBy(actor.id());
        row.setCancelledAt(Db.now(clock));
        row.setCancelReason(reason.strip());
        row.store();
        record(dsl, row, actor);
    }

    /** The published promo campaign with a shared code, whether or not it is open now. */
    public Optional<Campaign> withCode(DSLContext dsl, String normalizedCode) {
        return dsl.selectFrom(CAMPAIGN).where(CAMPAIGN.SHARED_CODE.eq(normalizedCode), CAMPAIGN.STATE.eq(State.PUBLISHED.name()))
                .fetchOptional(Campaigns::read);
    }

    /** The mail campaigns that can be claimed now, by anyone. */
    List<Campaign> openMail(DSLContext dsl) {
        return dsl.selectFrom(CAMPAIGN)
                .where(CAMPAIGN.KIND.eq(Kind.MAIL.name()), CAMPAIGN.STATE.eq(State.PUBLISHED.name()), CAMPAIGN.ENDS_AT.gt(Db.now(clock)))
                .orderBy(CAMPAIGN.PUBLISHED_AT.desc(), CAMPAIGN.CAMPAIGN_ID)
                .fetch(Campaigns::read).stream().filter(campaign -> campaign.open(clock.instant())).toList();
    }

    /** Whether the player is in the campaign's target; the platform is what the client reports. */
    public boolean eligible(DSLContext dsl, CampaignDef campaign, Account account, @Nullable String platform) {
        CampaignDef.Eligibility who = campaign.eligibility();
        return (who.registeredBefore() == null || account.createdAt().isBefore(who.registeredBefore()))
                && (who.accountClasses().isEmpty() || who.accountClasses().contains(account.accountClass().name()))
                && (who.players().isEmpty() || who.players().contains(account.id()))
                && (who.platforms().isEmpty() || platform != null && who.platforms().contains(platform))
                && (who.regions().isEmpty() || dsl.fetchExists(REGION, REGION.REGION_ID.eq((short) account.region().value()),
                        REGION.CODE.in(who.regions())));
    }

    private void check(DSLContext dsl, Campaign campaign) {
        CampaignDef def = campaign.definition();
        if (!def.rewards().isEmpty()) {
            grants.check(dsl, campaign.grant("check"));
        }
        for (String region : def.eligibility().regions()) {
            if (!dsl.fetchExists(REGION, REGION.CODE.eq(region))) {
                throw Db.conflict(def.kind().label() + " " + def.id() + " is for unknown region " + region);
            }
        }
    }

    private void record(DSLContext dsl, CampaignRecord row, Actor actor) {
        Events.of(clock, "campaign_changed").audit(actor).ref(row.getCampaignId()).with("kind", Kind.valueOf(row.getKind()))
                .with("state", State.valueOf(row.getState())).with("reason", row.getCancelReason()).record(dsl);
    }

    private static Campaign read(CampaignRecord row) {
        CampaignDef def = CampaignDef.parse(Kind.valueOf(row.getKind()), row.getCampaignId(), row.getContent());
        if (!def.contentHash().equals(row.getContentHash())) {
            throw new IllegalStateException("Content hash mismatch for " + name(row) + ". It is not what was imported");
        }
        return new Campaign(def, State.valueOf(row.getState()), new Actor(row.getAuthoredBy()),
                row.getApprovedBy() == null ? null : new Actor(row.getApprovedBy()), Db.instant(row.getPublishedAt()),
                Db.instant(row.getCancelledAt()), row.getCancelReason());
    }

    private static CampaignRecord row(DSLContext dsl, Kind kind, String id) {
        CampaignRecord row = dsl.selectFrom(CAMPAIGN).where(CAMPAIGN.KIND.eq(kind.name()), CAMPAIGN.CAMPAIGN_ID.eq(id)).fetchOne();
        if (row == null) {
            throw Db.notFound(kind.label(), id);
        }
        return row;
    }

    private static String name(CampaignRecord row) {
        return Kind.valueOf(row.getKind()).label() + " " + row.getCampaignId();
    }

    private static void require(CampaignRecord row, State state, String action) {
        if (!row.getState().equals(state.name())) {
            throw Db.conflict(name(row) + " is " + row.getState() + "; only one that is " + state + " can be " + action);
        }
    }
}
