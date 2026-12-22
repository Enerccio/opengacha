package org.opengacha.admin;

import static org.opengacha.persistence.jooq.Tables.GRANT_LINE;
import static org.opengacha.persistence.jooq.Tables.GRANT_PROPOSAL;
import static org.opengacha.persistence.jooq.Tables.GRANT_RECORD;
import static org.opengacha.persistence.jooq.Tables.MAIL;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.jooq.tables.records.GrantProposalRecord;
import org.opengacha.rewards.GrantLine;
import org.opengacha.rewards.GrantOutcome;
import org.opengacha.rewards.GrantRequest;
import org.opengacha.rewards.Grants;
import org.opengacha.rewards.MailRequest;
import org.opengacha.rewards.Mailbox;

/**
 * Grants and mail from admins (design §11.4, §11.6). Within the limits of their role and the grant
 * source's approval threshold an admin acts alone; for anything more they propose, and a second
 * admin approves, which makes the grant or sends the mail at once.
 */
public final class AdminGrants {

    /** The grant source of deposits into an account. */
    public static final String GRANT_SOURCE = "admin_grant";
    /** The grant source of mail. */
    public static final String MAIL_SOURCE = "mail";

    private static final Duration DAY = Duration.ofHours(24);
    private static final Actor SECOND_PERSON = new Actor("second-person");

    private final TransactionRunner runner;
    private final Clock clock;
    private final RandomSource random;
    private final Grants grants;
    private final Mailbox mailbox;

    public AdminGrants(TransactionRunner runner, Clock clock, RandomSource random, Grants grants, Mailbox mailbox) {
        this.runner = runner;
        this.clock = clock;
        this.random = random;
        this.grants = grants;
        this.mailbox = mailbox;
    }

    /** What an admin wants to give, and why. */
    public record Request(List<GrantLine> lines, @Nullable String reason, @Nullable String ticketRef) {}

    /** The text of a mail; its expiry may be null. */
    public record Text(String title, String body, @Nullable Instant expiresAt) {}

    /**
     * Grants directly.
     *
     * @param ref names the request, so that repeating it does nothing more
     * @throws DomainException {@code Forbidden} if it is more than the admin may give alone
     */
    public GrantOutcome grant(PlayerTransaction tx, String ref, Request request, Actor admin, RoleLimits limits) {
        GrantRequest grant = request(GRANT_SOURCE, "admin:" + ref, request, admin, null);
        if (!tx.dsl().fetchExists(GRANT_RECORD, GRANT_RECORD.PLAYER_ID.eq(tx.playerId().value()), GRANT_RECORD.SOURCE_ID.eq(GRANT_SOURCE),
                GRANT_RECORD.SOURCE_REF.eq(grant.sourceRef().value()))) {
            checkLimits(tx.dsl(), request.lines(), admin, limits);
        }
        return grants.grant(tx, grant);
    }

    /** Sends a mail directly; its attachments count towards the admin's limits when it is sent. */
    public UUID mail(PlayerTransaction tx, String ref, Request request, Text text, Actor admin, RoleLimits limits) {
        GrantRequest grant = request(MAIL_SOURCE, "admin:" + ref, request, admin, null);
        if (!request.lines().isEmpty() && !tx.dsl().fetchExists(MAIL, MAIL.PLAYER_ID.eq(tx.playerId().value()), MAIL.SOURCE_ID.eq(MAIL_SOURCE),
                MAIL.SOURCE_REF.eq(grant.sourceRef().value()))) {
            checkLimits(tx.dsl(), request.lines(), admin, limits);
        }
        return mailbox.send(tx, new MailRequest(grant, text.title(), text.body(), text.expiresAt()));
    }

    /**
     * Asks for a second admin's approval. Refused now if the grant source would not allow it even then.
     *
     * @param text for a mail; null for a grant
     */
    public Proposal propose(PlayerTransaction tx, Request request, @Nullable Text text, Actor admin) {
        if (request.lines().isEmpty()) {
            throw new DomainException(new DomainError.Validation("items", "A proposal must give something"));
        }
        if (text != null && (text.title().isBlank() || text.title().length() > MailRequest.MAX_TITLE || text.body().length() > MailRequest.MAX_BODY)) {
            throw new DomainException(new DomainError.Validation("title", "a mail needs a title of up to " + MailRequest.MAX_TITLE
                    + " characters and a body of up to " + MailRequest.MAX_BODY));
        }
        UUID id = UuidV7.next(clock, random);
        grants.check(tx.dsl(), request(text == null ? GRANT_SOURCE : MAIL_SOURCE, "proposal:" + id, request, admin, SECOND_PERSON));
        GrantProposalRecord row = tx.dsl().newRecord(GRANT_PROPOSAL);
        row.setProposalId(id);
        row.setPlayerId(tx.playerId().value());
        row.setRegionId((short) tx.playerId().region().value());
        row.setKind(text == null ? "GRANT" : "MAIL");
        row.setLines(GrantLine.write(request.lines()));
        row.setTitle(text == null ? null : text.title());
        row.setBody(text == null ? null : text.body());
        row.setExpiresAt(text == null || text.expiresAt() == null ? null : at(text.expiresAt()));
        row.setReason(request.reason());
        row.setTicketRef(request.ticketRef());
        row.setState(Proposal.State.PROPOSED.name());
        row.setProposedBy(admin.id());
        row.setProposedAt(at(clock.instant()));
        row.insert();
        event(tx.dsl(), row, admin);
        return read(row);
    }

    /** Approves a proposal and carries it out. If that fails, for instance on a daily limit, it stays open. */
    public Proposal approve(UUID id, Actor approver) {
        PlayerId player = runner.inTransaction(dsl -> proposal(dsl, id)).player();
        return runner.inPlayerTransaction(player, tx -> {
            GrantProposalRecord row = open(tx.dsl(), id);
            if (row.getProposedBy().equals(approver.id())) {
                throw new DomainException(new DomainError.Forbidden("You proposed this yourself; a second person must approve it"));
            }
            Proposal proposal = read(row);
            Request request = new Request(proposal.lines(), proposal.reason(), proposal.ticketRef());
            GrantRequest grant = request(proposal.mail() ? MAIL_SOURCE : GRANT_SOURCE, "proposal:" + id, request, new Actor(proposal.proposedBy()), approver);
            if (proposal.mail()) {
                mailbox.send(tx, new MailRequest(grant, proposal.title(), proposal.body() == null ? "" : proposal.body(), proposal.expiresAt()));
            } else {
                grants.grant(tx, grant);
            }
            return decide(tx.dsl(), row, Proposal.State.APPROVED, approver, null);
        });
    }

    /** Turns a proposal down. The person who made it may do this too, to take it back. */
    public Proposal reject(DSLContext dsl, UUID id, Actor actor, @Nullable String reason) {
        return decide(dsl, open(dsl, id), Proposal.State.REJECTED, actor, reason == null || reason.isBlank() ? null : reason.strip());
    }

    /** The open proposals, oldest first. */
    public List<Proposal> open(DSLContext dsl) {
        return dsl.selectFrom(GRANT_PROPOSAL).where(GRANT_PROPOSAL.STATE.eq(Proposal.State.PROPOSED.name()))
                .orderBy(GRANT_PROPOSAL.PROPOSED_AT).fetch(AdminGrants::read);
    }

    /** All proposals, newest first. */
    public List<Proposal> all(DSLContext dsl, int limit) {
        return dsl.selectFrom(GRANT_PROPOSAL).orderBy(GRANT_PROPOSAL.PROPOSED_AT.desc()).limit(limit).fetch(AdminGrants::read);
    }

    public Proposal proposal(DSLContext dsl, UUID id) {
        return read(row(dsl, id, false));
    }

    private void checkLimits(DSLContext dsl, List<GrantLine> lines, Actor admin, RoleLimits limits) {
        if (limits.perDay() == null) {
            return;
        }
        // one grant at a time per admin, so two at once cannot both fit under the limit
        dsl.select(DSL.field("pg_advisory_xact_lock(hashtext({0}))", Object.class, DSL.val("admin:" + admin.id()))).fetch();
        String refusal = limits.refusal(lines, given(dsl, admin));
        if (refusal != null) {
            throw new DomainException(new DomainError.Forbidden(refusal + ". Propose it for a second person to approve"));
        }
    }

    /** What the admin gave alone in the last 24 hours, directly and attached to mail. */
    private List<GrantLine> given(DSLContext dsl, Actor admin) {
        OffsetDateTime since = at(clock.instant().minus(DAY));
        List<GrantLine> given = new ArrayList<>(dsl.select(GRANT_LINE.CURRENCY_ID, GRANT_LINE.ITEM_ID, GRANT_LINE.AMOUNT)
                .from(GRANT_LINE).join(GRANT_RECORD).on(GRANT_RECORD.GRANT_ID.eq(GRANT_LINE.GRANT_ID))
                .where(GRANT_RECORD.ACTOR.eq(admin.id()), GRANT_RECORD.CREATED_AT.gt(since), GRANT_RECORD.SOURCE_ID.eq(GRANT_SOURCE),
                        GRANT_RECORD.APPROVED_BY.isNull())
                .fetch(row -> row.value1() != null ? GrantLine.currency(row.value1(), row.value3())
                        : GrantLine.item(row.value2(), Math.toIntExact(row.value3()))));
        dsl.select(MAIL.ATTACHMENTS).from(MAIL)
                .where(MAIL.ACTOR.eq(admin.id()), MAIL.CREATED_AT.gt(since), MAIL.SOURCE_ID.eq(MAIL_SOURCE), MAIL.APPROVED_BY.isNull())
                .fetch(MAIL.ATTACHMENTS).forEach(lines -> given.addAll(GrantLine.read(lines)));
        return given;
    }

    private Proposal decide(DSLContext dsl, GrantProposalRecord row, Proposal.State state, Actor actor, @Nullable String reason) {
        row.setState(state.name());
        row.setDecidedBy(actor.id());
        row.setDecidedAt(at(clock.instant()));
        row.setDecisionReason(reason);
        row.update();
        event(dsl, row, actor);
        return read(row);
    }

    private void event(DSLContext dsl, GrantProposalRecord row, Actor actor) {
        Events.of(clock, "grant_proposal_changed").player(new PlayerId(row.getPlayerId())).audit(actor).ref(row.getProposalId())
                .with("state", Proposal.State.valueOf(row.getState())).with("kind", row.getKind().toLowerCase(java.util.Locale.ROOT)).record(dsl);
    }

    private static GrantRequest request(String source, String ref, Request request, Actor admin, @Nullable Actor approver) {
        SourceRef sourceRef;
        try {
            sourceRef = new SourceRef(ref);
        } catch (IllegalArgumentException e) {
            throw new DomainException(new DomainError.Validation("source_ref", e.getMessage()));
        }
        return new GrantRequest(source, sourceRef, request.lines(), admin, approver, request.reason(), request.ticketRef());
    }

    private static GrantProposalRecord open(DSLContext dsl, UUID id) {
        GrantProposalRecord row = row(dsl, id, true);
        if (!row.getState().equals(Proposal.State.PROPOSED.name())) {
            throw new DomainException(new DomainError.Conflict("This proposal was already " + row.getState().toLowerCase(java.util.Locale.ROOT)
                    + " by " + row.getDecidedBy()));
        }
        return row;
    }

    private static GrantProposalRecord row(DSLContext dsl, UUID id, boolean lock) {
        var query = dsl.selectFrom(GRANT_PROPOSAL).where(GRANT_PROPOSAL.PROPOSAL_ID.eq(id));
        GrantProposalRecord row = lock ? query.forUpdate().fetchOne() : query.fetchOne();
        if (row == null) {
            throw new DomainException(new DomainError.NotFound("Proposal", id.toString()));
        }
        return row;
    }

    private static Proposal read(GrantProposalRecord row) {
        return new Proposal(row.getProposalId(), new PlayerId(row.getPlayerId()), GrantLine.read(row.getLines()), row.getTitle(), row.getBody(),
                instant(row.getExpiresAt()), row.getReason(), row.getTicketRef(), Proposal.State.valueOf(row.getState()), row.getProposedBy(),
                row.getProposedAt().toInstant(), row.getDecidedBy(), instant(row.getDecidedAt()), row.getDecisionReason());
    }

    private static OffsetDateTime at(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static @Nullable Instant instant(@Nullable OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }
}
