package org.opengacha.account;

import static org.opengacha.persistence.jooq.Tables.ACCOUNT_CHANGE;
import static org.opengacha.persistence.jooq.Tables.PLAYER;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.jooq.DSLContext;
import org.jooq.UpdateSetMoreStep;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.PlayerRecord;

/**
 * Admin changes to an account, each written to the append-only {@code account_change} log with
 * who made it and why (design §11.5).
 */
public final class AccountAdministration {

    /** Fields whose values may leave the server; of the others, such as the age, an event only says that they changed. */
    private static final Set<String> PLAIN_FIELDS = Set.of("account_class", "disabled", "flagged", "paid_random_opt_out");

    private final Clock clock;

    public AccountAdministration(Clock clock) {
        this.clock = clock;
    }

    /** Changes the account class. It affects reports and admin limits only, never gameplay. */
    public void changeClass(PlayerTransaction tx, AccountClass accountClass, Actor actor, String reason) {
        Account account = current(tx);
        if (account.accountClass() != accountClass) {
            write(tx, clock, "account_class", account.accountClass().name(), accountClass.name(), reason, actor,
                    update -> update.set(PLAYER.ACCOUNT_CLASS, accountClass.name()));
        }
    }

    /**
     * Sets the age status and guardian consent. Consent only means something for a minor; for any
     * other status it is cleared.
     */
    public void setAgeStatus(PlayerTransaction tx, AgeStatus status, boolean guardianConsent, Actor actor, String reason) {
        Account account = current(tx);
        boolean consent = status == AgeStatus.MINOR && guardianConsent;
        if (account.ageStatus() != status) {
            write(tx, clock, "age_status", account.ageStatus().name(), status.name(), reason, actor,
                    update -> update.set(PLAYER.AGE_STATUS, status.name()));
        }
        if (account.guardianConsent() != consent) {
            write(tx, clock, "guardian_consent", String.valueOf(account.guardianConsent()), String.valueOf(consent), reason,
                    actor, update -> update.set(PLAYER.GUARDIAN_CONSENT, consent));
        }
    }

    /** Sets the jurisdiction (ISO country code), or clears it with null. */
    public void setJurisdiction(PlayerTransaction tx, @Nullable String country, Actor actor, String reason) {
        String code = Countries.validated(country, "jurisdiction");
        Account account = current(tx);
        if (!Objects.equals(account.jurisdiction(), code)) {
            write(tx, clock, "jurisdiction", account.jurisdiction(), code, reason, actor,
                    update -> update.set(PLAYER.JURISDICTION, code));
        }
    }

    /**
     * Disables the account: it can no longer log in or play. Nothing it owns changes.
     *
     * @return false if it already was
     */
    public boolean disable(PlayerTransaction tx, Actor actor, String reason) {
        if (current(tx).disabled()) {
            return false;
        }
        write(tx, clock, "disabled", "false", "true", reason, actor, update -> update.set(PLAYER.DISABLED_AT, now()));
        return true;
    }

    /** Enables a disabled account again. */
    public boolean enable(PlayerTransaction tx, Actor actor, String reason) {
        if (!current(tx).disabled()) {
            return false;
        }
        write(tx, clock, "disabled", "true", "false", reason, actor, update -> update.setNull(PLAYER.DISABLED_AT));
        return true;
    }

    /** Marks the account for an admin to review. The player notices nothing. */
    public boolean flag(PlayerTransaction tx, Actor actor, String reason) {
        boolean flagged = current(tx).flaggedAt() != null;
        write(tx, clock, "flagged", String.valueOf(flagged), "true", reason, actor,
                update -> flagged ? update : update.set(PLAYER.FLAGGED_AT, now()));
        return !flagged;
    }

    /** Clears the review mark. */
    public boolean clearFlag(PlayerTransaction tx, Actor actor, String reason) {
        if (current(tx).flaggedAt() == null) {
            return false;
        }
        write(tx, clock, "flagged", "true", "false", reason, actor, update -> update.setNull(PLAYER.FLAGGED_AT));
        return true;
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** The account's audit log, oldest first. */
    public List<AccountChange> history(DSLContext dsl, PlayerId player) {
        return dsl.selectFrom(ACCOUNT_CHANGE)
                .where(ACCOUNT_CHANGE.PLAYER_ID.eq(player.value()))
                .orderBy(ACCOUNT_CHANGE.CHANGE_ID)
                .fetch(row -> new AccountChange(row.getField(), row.getOldValue(), row.getNewValue(), row.getReason(),
                        row.getChangedBy(), row.getChangedAt().toInstant()));
    }

    private static Account current(PlayerTransaction tx) {
        return Accounts.account(tx.dsl().selectFrom(PLAYER).where(PLAYER.PLAYER_ID.eq(tx.playerId().value())).fetchSingle());
    }

    /** Updates one field of the player row and logs it, in the caller's transaction. */
    static void write(PlayerTransaction tx, Clock clock, String field, @Nullable String oldValue, @Nullable String newValue,
            String reason, Actor actor, UnaryOperator<UpdateSetMoreStep<PlayerRecord>> change) {
        if (reason == null || reason.isBlank()) {
            throw new DomainException(new DomainError.Validation("reason", "An account change needs a reason"));
        }
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        change.apply(tx.dsl().update(PLAYER).set(PLAYER.UPDATED_AT, now))
                .where(PLAYER.PLAYER_ID.eq(tx.playerId().value()))
                .execute();
        tx.dsl().insertInto(ACCOUNT_CHANGE)
                .set(ACCOUNT_CHANGE.PLAYER_ID, tx.playerId().value())
                .set(ACCOUNT_CHANGE.REGION_ID, (short) tx.playerId().region().value())
                .set(ACCOUNT_CHANGE.FIELD, field)
                .set(ACCOUNT_CHANGE.OLD_VALUE, oldValue)
                .set(ACCOUNT_CHANGE.NEW_VALUE, newValue)
                .set(ACCOUNT_CHANGE.REASON, reason.strip())
                .set(ACCOUNT_CHANGE.CHANGED_BY, actor.id())
                .set(ACCOUNT_CHANGE.CHANGED_AT, now)
                .execute();
        boolean shown = PLAIN_FIELDS.contains(field);
        Events event = Events.of(clock, "account_changed").player(tx).with("field", field)
                .with("old", shown ? oldValue : null).with("new", shown ? newValue : null);
        (actor.id().startsWith("player:") ? event.by(actor) : event.audit(actor)).record(tx.dsl());
    }
}
