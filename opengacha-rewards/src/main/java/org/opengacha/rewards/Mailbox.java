package org.opengacha.rewards;

import static org.opengacha.persistence.jooq.Tables.MAIL;
import static org.opengacha.persistence.jooq.Tables.MAIL_CLAIM;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jooq.DSLContext;
import org.opengacha.account.Account;
import org.opengacha.account.Accounts;
import org.opengacha.audit.Events;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.config.CampaignDef;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.MailRecord;

/**
 * Players' inboxes (design §11.7): mail campaigns, stored once and matched when a player looks,
 * and mail to one player. Attachments enter the account when they are claimed, never before, and
 * only once.
 */
public final class Mailbox {

    /** The source of mail the server writes itself, without attachments. */
    static final String NOTICE = "notice";

    private final Clock clock;
    private final RandomSource random;
    private final Accounts accounts;
    private final Campaigns campaigns;
    private final Grants grants;

    public Mailbox(Clock clock, RandomSource random, Accounts accounts, Campaigns campaigns, Grants grants) {
        this.clock = clock;
        this.random = random;
        this.accounts = accounts;
        this.campaigns = campaigns;
        this.grants = grants;
    }

    /**
     * Sends a mail. Sending it again with the same source and reference returns the first one.
     * What is attached is checked against the source's policy now; daily limits count when it is claimed.
     */
    public UUID send(PlayerTransaction tx, MailRequest request) {
        GrantRequest grant = request.grant();
        if (request.title().isBlank() || request.title().length() > MailRequest.MAX_TITLE) {
            throw Db.invalid("title", "must have 1 to " + MailRequest.MAX_TITLE + " characters");
        }
        if (request.body().length() > MailRequest.MAX_BODY) {
            throw Db.invalid("body", "must have at most " + MailRequest.MAX_BODY + " characters");
        }
        String attachments = Db.write(grant.lines());
        MailRecord earlier = tx.dsl().selectFrom(MAIL).where(MAIL.PLAYER_ID.eq(tx.playerId().value()), MAIL.SOURCE_ID.eq(grant.source()),
                MAIL.SOURCE_REF.eq(grant.sourceRef().value())).fetchOne();
        if (earlier != null) {
            if (!Db.read(earlier.getAttachments()).equals(grant.lines())) {
                throw Db.conflict("Mail " + grant.source() + " " + grant.sourceRef() + " was already sent with other attachments");
            }
            return earlier.getMailId();
        }
        if (request.expiresAt() != null && !request.expiresAt().isAfter(clock.instant())) {
            throw Db.invalid("expires_at", "is in the past");
        }
        if (!grant.lines().isEmpty()) {
            grants.check(tx.dsl(), grant);
        }
        UUID id = UuidV7.next(clock, random);
        tx.dsl().insertInto(MAIL)
                .set(MAIL.MAIL_ID, id)
                .set(MAIL.PLAYER_ID, tx.playerId().value())
                .set(MAIL.REGION_ID, (short) tx.playerId().region().value())
                .set(MAIL.SOURCE_ID, grant.source())
                .set(MAIL.SOURCE_REF, grant.sourceRef().value())
                .set(MAIL.TITLE, request.title())
                .set(MAIL.BODY, request.body())
                .set(MAIL.ATTACHMENTS, attachments)
                .set(MAIL.ACTOR, grant.actor().id())
                .set(MAIL.APPROVED_BY, grant.approvedBy() == null ? null : grant.approvedBy().id())
                .set(MAIL.REASON, grant.reason())
                .set(MAIL.TICKET_REF, grant.ticketRef())
                .set(MAIL.CREATED_AT, Db.now(clock))
                .set(MAIL.EXPIRES_AT, request.expiresAt() == null ? null : Db.at(request.expiresAt()))
                .execute();
        Events.of(clock, "mail_sent").player(tx).by(grant.actor()).ref(id).with("source", grant.source()).with("source_ref", grant.sourceRef())
                .with("approved_by", grant.approvedBy()).with("items", Db.items(grant.lines())).record(tx.dsl());
        return id;
    }

    /** What the player sees: everything not expired, unclaimed first, then newest first. */
    public List<MailView> inbox(DSLContext dsl, PlayerId player) {
        Account account = account(dsl, player);
        Map<String, Instant> claimed = dsl.selectFrom(MAIL_CLAIM).where(MAIL_CLAIM.PLAYER_ID.eq(player.value()))
                .fetchMap(MAIL_CLAIM.CAMPAIGN_ID, row -> row.getClaimedAt().toInstant());
        List<MailView> inbox = new ArrayList<>();
        for (Campaign campaign : campaigns.openMail(dsl)) {
            if (campaigns.eligible(dsl, campaign.definition(), account, null)) {
                inbox.add(view(campaign, claimed.get(campaign.id())));
            }
        }
        dsl.selectFrom(MAIL)
                .where(MAIL.PLAYER_ID.eq(player.value()), MAIL.EXPIRES_AT.isNull().or(MAIL.EXPIRES_AT.gt(Db.now(clock))))
                .orderBy(MAIL.CREATED_AT.desc()).limit(200)
                .forEach(row -> inbox.add(view(row)));
        inbox.sort(Comparator.comparing((MailView mail) -> mail.claimedAt() != null)
                .thenComparing(MailView::sentAt, Comparator.reverseOrder()).thenComparing(MailView::id));
        return inbox;
    }

    /** Takes a mail's attachments, or dismisses one without any. Claiming it again changes nothing. */
    public MailView claim(PlayerTransaction tx, String id) {
        return id.length() == 36 && Character.isDigit(id.charAt(0)) ? claimSingle(tx, id) : claimCampaign(tx, id);
    }

    private MailView claimSingle(PlayerTransaction tx, String id) {
        UUID mailId;
        try {
            mailId = UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw Db.notFound("Mail", id);
        }
        MailRecord row = tx.dsl().selectFrom(MAIL).where(MAIL.MAIL_ID.eq(mailId), MAIL.PLAYER_ID.eq(tx.playerId().value())).fetchOne();
        if (row == null) {
            throw Db.notFound("Mail", id);
        }
        if (row.getClaimedAt() != null) {
            return view(row);
        }
        if (row.getExpiresAt() != null && !row.getExpiresAt().toInstant().isAfter(clock.instant())) {
            throw Db.conflict("This mail has expired");
        }
        List<GrantLine> lines = Db.read(row.getAttachments());
        if (!lines.isEmpty()) {
            row.setGrantId(grants.grant(tx, new GrantRequest(row.getSourceId(), new SourceRef("mail:" + mailId), lines, new Actor(row.getActor()),
                    row.getApprovedBy() == null ? null : new Actor(row.getApprovedBy()), row.getReason(), row.getTicketRef())).grantId());
        }
        row.setClaimedAt(Db.now(clock));
        row.update();
        Events.of(clock, "mail_claimed").player(tx).ref(mailId).with("grant_id", row.getGrantId()).record(tx.dsl());
        return view(row);
    }

    private MailView claimCampaign(PlayerTransaction tx, String id) {
        DSLContext dsl = tx.dsl();
        Campaign campaign = campaigns.campaign(dsl, CampaignDef.Kind.MAIL, id);
        var earlier = dsl.selectFrom(MAIL_CLAIM)
                .where(MAIL_CLAIM.CAMPAIGN_ID.eq(id), MAIL_CLAIM.PLAYER_ID.eq(tx.playerId().value())).fetchOne();
        if (earlier != null) {
            return view(campaign, earlier.getClaimedAt().toInstant());
        }
        if (campaign.publishedAt() == null || !campaigns.eligible(dsl, campaign.definition(), account(dsl, tx.playerId()), null)) {
            throw Db.notFound(CampaignDef.Kind.MAIL.label(), id); // as if it did not exist
        }
        if (!campaign.open(clock.instant())) {
            throw Db.conflict("This mail cannot be claimed now");
        }
        Long grantId = campaign.definition().rewards().isEmpty() ? null : (Long) grants.grant(tx, campaign.grant("campaign:" + id)).grantId();
        Instant now = clock.instant();
        dsl.insertInto(MAIL_CLAIM)
                .set(MAIL_CLAIM.CAMPAIGN_ID, id)
                .set(MAIL_CLAIM.PLAYER_ID, tx.playerId().value())
                .set(MAIL_CLAIM.REGION_ID, (short) tx.playerId().region().value())
                .set(MAIL_CLAIM.GRANT_ID, grantId)
                .set(MAIL_CLAIM.CLAIMED_AT, Db.at(now))
                .execute();
        Events.of(now, "mail_claimed").player(tx).ref(id).with("campaign", id).with("grant_id", grantId).record(dsl);
        return view(campaign, now);
    }

    /** How many players claimed a campaign. */
    public int claims(DSLContext dsl, String campaign) {
        return dsl.fetchCount(MAIL_CLAIM, MAIL_CLAIM.CAMPAIGN_ID.eq(campaign));
    }

    private Account account(DSLContext dsl, PlayerId player) {
        return accounts.find(dsl, player).orElseThrow(() -> Db.notFound("Player", player));
    }

    private static MailView view(Campaign campaign, @org.jspecify.annotations.Nullable Instant claimedAt) {
        CampaignDef def = campaign.definition();
        CampaignDef.Mail mail = Objects.requireNonNull(def.mail());
        Instant published = Objects.requireNonNull(campaign.publishedAt());
        return new MailView(def.id(), mail.title(), mail.body(), GrantLine.of(def.rewards()),
                def.from() != null && def.from().isAfter(published) ? def.from() : published, def.until(), claimedAt);
    }

    private static MailView view(MailRecord row) {
        return new MailView(row.getMailId().toString(), row.getTitle(), row.getBody(), Db.read(row.getAttachments()),
                row.getCreatedAt().toInstant(), Db.instant(row.getExpiresAt()), Db.instant(row.getClaimedAt()));
    }
}
