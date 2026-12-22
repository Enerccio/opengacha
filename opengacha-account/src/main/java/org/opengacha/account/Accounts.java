package org.opengacha.account;

import static org.opengacha.persistence.jooq.Tables.LOGIN_IDENTITY;
import static org.opengacha.persistence.jooq.Tables.PLAYER;
import static org.opengacha.persistence.jooq.Tables.REGION;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.random.RandomSource;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.PlayerRecord;

/**
 * Creates and finds accounts.
 *
 * <p>A login identity owns at most one account per region; a person can have accounts in several
 * regions, each with its own economy (design §14.2). The region of an account never changes.
 */
public final class Accounts {

    private static final int ID_ATTEMPTS = 8;

    private final Clock clock;
    private final RandomSource random;

    public Accounts(Clock clock, RandomSource random) {
        this.clock = clock;
        this.random = random;
    }

    /**
     * Creates an account in {@code region} for {@code identity}. The player ID embeds the region
     * and a random region-local number, so IDs reveal neither the order nor the number of accounts.
     *
     * @param jurisdiction ISO country code, if the client knows it
     * @throws DomainException {@code NotFound} for an unknown region, {@code Conflict} if the
     *     identity already has an account there, {@code Validation} for a bad name or country
     */
    public Account create(DSLContext dsl, RegionId region, LoginIdentity identity, @Nullable String displayName,
            @Nullable String jurisdiction) {
        if (!dsl.fetchExists(REGION, REGION.REGION_ID.eq((short) region.value()))) {
            throw new DomainException(new DomainError.NotFound("Region", region.toString()));
        }
        String name = DisplayNames.validated(displayName);
        String country = Countries.validated(jurisdiction, "jurisdiction");
        if (findByIdentity(dsl, identity, region).isPresent()) {
            throw conflict(identity, region);
        }
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        PlayerId id = insertPlayer(dsl, region, name, country, now);
        int linked = dsl.insertInto(LOGIN_IDENTITY)
                .set(LOGIN_IDENTITY.PROVIDER, identity.provider())
                .set(LOGIN_IDENTITY.SUBJECT, identity.subject())
                .set(LOGIN_IDENTITY.REGION_ID, (short) region.value())
                .set(LOGIN_IDENTITY.PLAYER_ID, id.value())
                .set(LOGIN_IDENTITY.CREATED_AT, now)
                .onConflictDoNothing()
                .execute();
        if (linked == 0) {
            throw conflict(identity, region); // created concurrently; this transaction rolls back
        }
        Events.of(clock, "account_created").player(id).record(dsl);
        return find(dsl, id).orElseThrow();
    }

    private PlayerId insertPlayer(DSLContext dsl, RegionId region, @Nullable String name, @Nullable String country,
            OffsetDateTime now) {
        for (int attempt = 0; attempt < ID_ATTEMPTS; attempt++) {
            long local = random.nextLong() & PlayerId.MAX_LOCAL;
            if (local == 0) {
                continue;
            }
            PlayerId id = PlayerId.of(region, local);
            int inserted = dsl.insertInto(PLAYER)
                    .set(PLAYER.PLAYER_ID, id.value())
                    .set(PLAYER.REGION_ID, (short) region.value())
                    .set(PLAYER.ACCOUNT_CLASS, AccountClass.PLAYER.name())
                    .set(PLAYER.DISPLAY_NAME, name)
                    .set(PLAYER.JURISDICTION, country)
                    .set(PLAYER.AGE_STATUS, AgeStatus.UNKNOWN.name())
                    .set(PLAYER.GUARDIAN_CONSENT, false)
                    .set(PLAYER.CREATED_AT, now)
                    .set(PLAYER.UPDATED_AT, now)
                    .onConflictDoNothing()
                    .execute();
            if (inserted == 1) {
                return id;
            }
        }
        throw new IllegalStateException("No free player ID in region " + region + " after " + ID_ATTEMPTS + " attempts");
    }

    public Optional<Account> find(DSLContext dsl, PlayerId id) {
        return dsl.selectFrom(PLAYER).where(PLAYER.PLAYER_ID.eq(id.value())).fetchOptional().map(Accounts::account);
    }

    /** Whether the account is disabled; false for an unknown player. */
    public boolean disabled(DSLContext dsl, PlayerId id) {
        return dsl.fetchExists(PLAYER, PLAYER.PLAYER_ID.eq(id.value()), PLAYER.DISABLED_AT.isNotNull());
    }

    /** The account {@code identity} owns in {@code region}. */
    public Optional<Account> findByIdentity(DSLContext dsl, LoginIdentity identity, RegionId region) {
        return dsl.select(PLAYER.fields())
                .from(LOGIN_IDENTITY)
                .join(PLAYER).on(PLAYER.PLAYER_ID.eq(LOGIN_IDENTITY.PLAYER_ID))
                .where(LOGIN_IDENTITY.PROVIDER.eq(identity.provider()),
                        LOGIN_IDENTITY.SUBJECT.eq(identity.subject()),
                        LOGIN_IDENTITY.REGION_ID.eq((short) region.value()))
                .fetchOptional()
                .map(row -> account(row.into(PLAYER)));
    }

    /** The account directory (design §14.3): every region account of one identity, by region. */
    public List<Account> directory(DSLContext dsl, LoginIdentity identity) {
        return dsl.select(PLAYER.fields())
                .from(LOGIN_IDENTITY)
                .join(PLAYER).on(PLAYER.PLAYER_ID.eq(LOGIN_IDENTITY.PLAYER_ID))
                .where(LOGIN_IDENTITY.PROVIDER.eq(identity.provider()), LOGIN_IDENTITY.SUBJECT.eq(identity.subject()))
                .orderBy(LOGIN_IDENTITY.REGION_ID)
                .fetch(row -> account(row.into(PLAYER)));
    }

    /** Lets another identity log in to the same account, e.g. a second provider. */
    public void link(PlayerTransaction tx, LoginIdentity identity) {
        RegionId region = tx.playerId().region();
        int linked = tx.dsl().insertInto(LOGIN_IDENTITY)
                .set(LOGIN_IDENTITY.PROVIDER, identity.provider())
                .set(LOGIN_IDENTITY.SUBJECT, identity.subject())
                .set(LOGIN_IDENTITY.REGION_ID, (short) region.value())
                .set(LOGIN_IDENTITY.PLAYER_ID, tx.playerId().value())
                .set(LOGIN_IDENTITY.CREATED_AT, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .onConflictDoNothing()
                .execute();
        if (linked == 0) {
            throw conflict(identity, region);
        }
    }

    /** The player changes their own display name. */
    public Account rename(PlayerTransaction tx, @Nullable String displayName) {
        tx.dsl().update(PLAYER)
                .set(PLAYER.DISPLAY_NAME, DisplayNames.validated(displayName))
                .set(PLAYER.UPDATED_AT, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .where(PLAYER.PLAYER_ID.eq(tx.playerId().value()))
                .execute();
        return find(tx.dsl(), tx.playerId()).orElseThrow();
    }

    /**
     * The player declares their age, once: only while it is unknown. Later corrections are admin
     * changes ({@link AccountAdministration#setAgeStatus}).
     */
    public Account declareAge(PlayerTransaction tx, AgeStatus status) {
        Account account = find(tx.dsl(), tx.playerId()).orElseThrow();
        if (status == AgeStatus.UNKNOWN) {
            throw new DomainException(new DomainError.Validation("age_status", "declare MINOR or ADULT"));
        }
        if (account.ageStatus() != AgeStatus.UNKNOWN) {
            throw new DomainException(new DomainError.Conflict(
                    "The age status is already " + account.ageStatus() + "; ask support to correct it"));
        }
        AccountAdministration.write(tx, clock, "age_status", AgeStatus.UNKNOWN.name(), status.name(),
                "declared by the player", new Actor("player:" + tx.playerId()),
                update -> update.set(PLAYER.AGE_STATUS, status.name()));
        return find(tx.dsl(), tx.playerId()).orElseThrow();
    }

    static Account account(PlayerRecord row) {
        return new Account(
                new PlayerId(row.getPlayerId()),
                new RegionId(row.getRegionId()),
                AccountClass.valueOf(row.getAccountClass()),
                row.getDisplayName(),
                row.getJurisdiction(),
                row.getStoreCountry(),
                AgeStatus.valueOf(row.getAgeStatus()),
                row.getGuardianConsent(),
                row.getCreatedAt().toInstant(),
                row.getDisabledAt() == null ? null : row.getDisabledAt().toInstant(),
                row.getFlaggedAt() == null ? null : row.getFlaggedAt().toInstant(),
                row.getPaidRandomOptOut());
    }

    /** The storefront country the client reports (ISO code), or null if it no longer knows. It decides the price currency. */
    public Account setStoreCountry(PlayerTransaction tx, @Nullable String country) {
        String code = Countries.validated(country, "store_country");
        Account account = find(tx.dsl(), tx.playerId()).orElseThrow();
        if (!java.util.Objects.equals(account.storeCountry(), code)) {
            AccountAdministration.write(tx, clock, "store_country", account.storeCountry(), code, "reported by the client",
                    new Actor("player:" + tx.playerId()), update -> update.set(PLAYER.STORE_COUNTRY, code));
        }
        return find(tx.dsl(), tx.playerId()).orElseThrow();
    }

    /** The player switches paying for random rewards with paid currency off, or on again. */
    public Account optOutOfPaidRandom(PlayerTransaction tx, boolean optOut) {
        Account account = find(tx.dsl(), tx.playerId()).orElseThrow();
        if (account.paidRandomOptOut() != optOut) {
            AccountAdministration.write(tx, clock, "paid_random_opt_out", String.valueOf(account.paidRandomOptOut()),
                    String.valueOf(optOut), "chosen by the player", new Actor("player:" + tx.playerId()),
                    update -> update.set(PLAYER.PAID_RANDOM_OPT_OUT, optOut));
        }
        return find(tx.dsl(), tx.playerId()).orElseThrow();
    }

    private static DomainException conflict(LoginIdentity identity, RegionId region) {
        return new DomainException(new DomainError.Conflict(
                "This login already has an account in region " + region));
    }
}
