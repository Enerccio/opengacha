package org.opengacha.admin;

import static org.opengacha.persistence.jooq.Tables.STAFF_CHANGE;
import static org.opengacha.persistence.jooq.Tables.STAFF_USER;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.admin.StaffChange.Action;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.persistence.jooq.tables.records.StaffChangeRecord;
import org.opengacha.persistence.jooq.tables.records.StaffUserRecord;

/**
 * Operators with a password in the database. Whatever lets somebody in, or gives them more, is
 * asked for by one admin and approved by another; otherwise one admin could create their own
 * second person. Shutting somebody out takes only one.
 *
 * <p>Nobody ever knows another one's password: the approver gets a one-time code, and the user
 * chooses the password with it.
 */
public final class StaffUsers {

    public static final int MIN_PASSWORD = 12;
    /** bcrypt reads no more than this. */
    private static final int MAX_PASSWORD_BYTES = 72;
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._@+-]{0,63}");

    private final Clock clock;
    private final RandomSource random;
    private final PasswordHashing passwords;
    private final Set<String> knownRoles;
    private final Duration setupCodeValid;
    /** Compared with when there is no such user, so that the time it takes does not tell. */
    private final String nobody;

    /** @param random must be unpredictable: setup codes come from it */
    public StaffUsers(Clock clock, RandomSource random, PasswordHashing passwords, Set<String> knownRoles, Duration setupCodeValid) {
        this.clock = clock;
        this.random = random;
        this.passwords = passwords;
        this.knownRoles = Set.copyOf(knownRoles);
        this.setupCodeValid = setupCodeValid;
        this.nobody = passwords.hash("nobody has this password");
    }

    // ---------------------------------------------------------------- signing in

    /** The user, if this is their password and they are not disabled. */
    public Optional<StaffUser> authenticate(DSLContext dsl, String name, String password) {
        StaffUserRecord row = dsl.fetchOne(STAFF_USER, STAFF_USER.NAME.eq(name.strip().toLowerCase(Locale.ROOT)));
        String hash = row == null ? null : row.getPasswordHash();
        boolean fits = password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES;
        boolean right = passwords.matches(fits ? password : "", hash == null ? nobody : hash);
        return right && fits && hash != null && !row.getDisabled() ? Optional.of(user(row)) : Optional.empty();
    }

    public Optional<StaffUser> find(DSLContext dsl, String name) {
        return dsl.fetchOptional(STAFF_USER, STAFF_USER.NAME.eq(name)).map(StaffUsers::user);
    }

    /**
     * Sets a user's password, with their current one or a setup code. Ends their other sessions.
     *
     * @return false if neither fits; nothing says which part was wrong
     */
    public boolean setPassword(DSLContext dsl, String name, String currentOrCode, String password) {
        if (password.length() < MIN_PASSWORD || password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new DomainException(new DomainError.Validation("new_password",
                    "must have at least " + MIN_PASSWORD + " characters and at most " + MAX_PASSWORD_BYTES + " bytes"));
        }
        StaffUserRecord row = dsl.selectFrom(STAFF_USER).where(STAFF_USER.NAME.eq(name.strip().toLowerCase(Locale.ROOT))).forUpdate().fetchOne();
        boolean current = authenticate(dsl, name, currentOrCode).isPresent();
        if (row == null || row.getDisabled() || !current && !codeFits(row, currentOrCode)) {
            return false;
        }
        row.setPasswordHash(passwords.hash(password));
        row.setSetupCodeHash(null);
        row.setSetupCodeUntil(null);
        update(row);
        event(dsl, row.getName(), new Actor(row.getName()), "password_set", null);
        return true;
    }

    private boolean codeFits(StaffUserRecord row, String code) {
        return row.getSetupCodeHash() != null && row.getSetupCodeUntil().isAfter(now())
                && MessageDigest.isEqual(row.getSetupCodeHash().getBytes(StandardCharsets.US_ASCII), sha256(code.strip()).getBytes(StandardCharsets.US_ASCII));
    }

    // ---------------------------------------------------------------- changes

    public List<StaffUser> all(DSLContext dsl) {
        return dsl.selectFrom(STAFF_USER).orderBy(STAFF_USER.NAME).fetch().map(StaffUsers::user);
    }

    public StaffChange propose(DSLContext dsl, Action action, String name, Set<String> roles, String reason, Actor admin) {
        if (!NAME.matcher(name).matches()) {
            throw new DomainException(new DomainError.Validation("name", "has up to 64 lower-case letters, digits and . _ @ + -"));
        }
        if (reason.isBlank()) {
            throw new DomainException(new DomainError.Validation("reason", "is required"));
        }
        boolean changesRoles = action == Action.CREATE || action == Action.ROLES;
        if (changesRoles && (roles.isEmpty() || !knownRoles.containsAll(roles))) {
            throw new DomainException(new DomainError.Validation("roles", "must be some of " + new TreeSet<>(knownRoles)));
        }
        requirePossible(action, name, dsl.fetchOne(STAFF_USER, STAFF_USER.NAME.eq(name)));
        StaffChangeRecord row = dsl.newRecord(STAFF_CHANGE);
        row.setChangeId(UuidV7.next(clock, random));
        row.setName(name);
        row.setAction(action.name());
        row.setRoles(changesRoles ? new TreeSet<>(roles).toArray(String[]::new) : null);
        row.setReason(reason.strip());
        row.setState(Proposal.State.PROPOSED.name());
        row.setProposedBy(admin.id());
        row.setProposedAt(now());
        row.insert();
        event(dsl, row, admin);
        return read(row);
    }

    /** Approves a change and carries it out. */
    public StaffChange.Approved approve(DSLContext dsl, UUID id, Actor approver) {
        StaffChangeRecord row = open(dsl, id);
        if (row.getProposedBy().equals(approver.id()) || row.getName().equals(approver.id())) {
            throw new DomainException(new DomainError.Forbidden("Somebody else must approve what you proposed, or what is about yourself"));
        }
        Action action = Action.valueOf(row.getAction());
        StaffUserRecord user = dsl.selectFrom(STAFF_USER).where(STAFF_USER.NAME.eq(row.getName())).forUpdate().fetchOne();
        requirePossible(action, row.getName(), user);
        String code = null;
        if (user == null) {
            user = dsl.newRecord(STAFF_USER);
            user.setName(row.getName());
            user.setDisabled(false);
            user.setCredentialsVersion(0);
            user.setCreatedAt(now());
        }
        if (row.getRoles() != null) {
            user.setRoles(row.getRoles());
        }
        if (action == Action.ENABLE) {
            user.setDisabled(false);
        }
        if (action == Action.CREATE || action == Action.RESET_PASSWORD) {
            code = code();
            user.setPasswordHash(null);
            user.setSetupCodeHash(sha256(code));
            user.setSetupCodeUntil(now().plus(setupCodeValid));
        }
        update(user);
        return new StaffChange.Approved(decide(dsl, row, Proposal.State.APPROVED, approver, null), code);
    }

    /** Turns a change down. The person who asked for it may do this too, to take it back. */
    public StaffChange reject(DSLContext dsl, UUID id, Actor actor, @Nullable String reason) {
        return decide(dsl, open(dsl, id), Proposal.State.REJECTED, actor, reason);
    }

    /** Shuts a user out at once. */
    public StaffUser disable(DSLContext dsl, String name, String reason, Actor admin) {
        if (reason.isBlank()) {
            throw new DomainException(new DomainError.Validation("reason", "is required"));
        }
        StaffUserRecord row = dsl.selectFrom(STAFF_USER).where(STAFF_USER.NAME.eq(name)).forUpdate().fetchOne();
        if (row == null) {
            throw new DomainException(new DomainError.NotFound("Staff user", name));
        }
        if (!row.getDisabled()) {
            row.setDisabled(true);
            row.setSetupCodeHash(null);
            row.setSetupCodeUntil(null);
            update(row);
            event(dsl, name, admin, "disabled", reason.strip());
        }
        return user(row);
    }

    /** The open changes, oldest first. */
    public List<StaffChange> open(DSLContext dsl) {
        return dsl.selectFrom(STAFF_CHANGE).where(STAFF_CHANGE.STATE.eq(Proposal.State.PROPOSED.name())).orderBy(STAFF_CHANGE.PROPOSED_AT).fetch()
                .map(StaffUsers::read);
    }

    /** All changes, newest first. */
    public List<StaffChange> changes(DSLContext dsl, int limit) {
        return dsl.selectFrom(STAFF_CHANGE).orderBy(STAFF_CHANGE.PROPOSED_AT.desc()).limit(limit).fetch().map(StaffUsers::read);
    }

    private static void requirePossible(Action action, String name, @Nullable StaffUserRecord user) {
        if (action == Action.CREATE && user != null) {
            throw new DomainException(new DomainError.Conflict("There is already a staff user " + name));
        }
        if (action != Action.CREATE && user == null) {
            throw new DomainException(new DomainError.NotFound("Staff user", name));
        }
        if (action == Action.ENABLE && !user.getDisabled()) {
            throw new DomainException(new DomainError.Conflict(name + " is not disabled"));
        }
    }

    private StaffChange decide(DSLContext dsl, StaffChangeRecord row, Proposal.State state, Actor actor, @Nullable String reason) {
        row.setState(state.name());
        row.setDecidedBy(actor.id());
        row.setDecidedAt(now());
        row.setDecisionReason(reason == null || reason.isBlank() ? null : reason.strip());
        row.update();
        event(dsl, row, actor);
        return read(row);
    }

    private static StaffChangeRecord open(DSLContext dsl, UUID id) {
        StaffChangeRecord row = dsl.selectFrom(STAFF_CHANGE).where(STAFF_CHANGE.CHANGE_ID.eq(id)).forUpdate().fetchOne();
        if (row == null) {
            throw new DomainException(new DomainError.NotFound("Staff change", id.toString()));
        }
        if (!row.getState().equals(Proposal.State.PROPOSED.name())) {
            throw new DomainException(new DomainError.Conflict("This change was already " + row.getState().toLowerCase(Locale.ROOT)
                    + " by " + row.getDecidedBy()));
        }
        return row;
    }

    private void update(StaffUserRecord row) {
        row.setCredentialsVersion(row.getCredentialsVersion() + 1);
        row.setUpdatedAt(now());
        row.store();
    }

    private void event(DSLContext dsl, StaffChangeRecord row, Actor actor) {
        Events.of(clock, "staff_change_changed").audit(actor).ref(row.getChangeId()).with("state", Proposal.State.valueOf(row.getState()))
                .with("action", Action.valueOf(row.getAction())).with("user", row.getName())
                .with("roles", row.getRoles() == null ? null : List.of(row.getRoles())).record(dsl);
    }

    private void event(DSLContext dsl, String name, Actor actor, String what, @Nullable String reason) {
        Events.of(clock, "staff_user_changed").audit(actor).ref(name).with("change", what).with("reason", reason).record(dsl);
    }

    /** More than 150 random bits: nobody guesses that, so a plain hash of it is enough. */
    private String code() {
        StringBuilder code = new StringBuilder();
        String letters = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"; // none easily mistaken for another
        for (int i = 0; i < 32; i++) {
            code.append(i > 0 && i % 8 == 0 ? "-" : "").append(letters.charAt(random.nextInt(letters.length())));
        }
        return code.toString();
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static StaffUser user(StaffUserRecord row) {
        return new StaffUser(row.getName(), Set.of(row.getRoles()), row.getPasswordHash() != null, row.getDisabled(), row.getCredentialsVersion());
    }

    private static StaffChange read(StaffChangeRecord row) {
        return new StaffChange(row.getChangeId(), row.getName(), Action.valueOf(row.getAction()), row.getRoles() == null ? Set.of() : Set.of(row.getRoles()),
                row.getReason(), Proposal.State.valueOf(row.getState()), row.getProposedBy(), row.getProposedAt().toInstant(), row.getDecidedBy(),
                row.getDecidedAt() == null ? null : row.getDecidedAt().toInstant(), row.getDecisionReason());
    }
}
