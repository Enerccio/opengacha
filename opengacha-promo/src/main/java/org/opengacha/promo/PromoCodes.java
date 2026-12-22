package org.opengacha.promo;

import static org.opengacha.persistence.jooq.Tables.PROMO_BATCH;
import static org.opengacha.persistence.jooq.Tables.PROMO_CODE;
import static org.opengacha.persistence.jooq.Tables.PROMO_COUNTER;
import static org.opengacha.persistence.jooq.Tables.PROMO_REDEMPTION;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.Account;
import org.opengacha.account.Accounts;
import org.opengacha.audit.Events;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.config.CampaignDef;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.jooq.tables.records.PromoCodeRecord;
import org.opengacha.rewards.Campaign;
import org.opengacha.rewards.Campaigns;
import org.opengacha.rewards.GrantLine;
import org.opengacha.rewards.Grants;

/**
 * Promo codes (design §11.9): one code for everyone, or single-use codes. Single-use codes are
 * stored only as HMAC-SHA-256 with a server key, so a copy of the database holds nothing to
 * redeem.
 */
public final class PromoCodes {

    /** Codes one batch may have, as they are returned in one piece. */
    public static final int MAX_BATCH = 100_000;

    /** No 0, 1, I or O: 32 characters, 5 bits each, so 80 bits per code. */
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int LENGTH = 16;
    private static final int GROUP = 4;
    private static final int MIN_KEY = 32;

    private final Clock clock;
    private final RandomSource random;
    private final Accounts accounts;
    private final Campaigns campaigns;
    private final Grants grants;
    private final byte @Nullable [] key;

    /**
     * @param key the server key single-use codes are hashed with, at least 32 characters; null if
     *     there is none, so only shared codes work. Codes generated with another key are lost.
     */
    public PromoCodes(Clock clock, RandomSource random, Accounts accounts, Campaigns campaigns, Grants grants, @Nullable String key) {
        this.clock = clock;
        this.random = random;
        this.accounts = accounts;
        this.campaigns = campaigns;
        this.grants = grants;
        if (key != null && key.length() < MIN_KEY) {
            throw new IllegalArgumentException("The promo code key needs at least " + MIN_KEY + " characters");
        }
        this.key = key == null ? null : key.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Generates single-use codes, up to the number the campaign was approved for. This is the only
     * time they can be read.
     */
    public List<String> generate(DSLContext dsl, String campaignId, int count, Actor actor) {
        if (key == null) {
            throw conflict("Single-use codes need a server key");
        }
        if (count < 1 || count > MAX_BATCH) {
            throw new DomainException(new DomainError.Validation("count", "must be between 1 and " + MAX_BATCH));
        }
        // one batch at a time per campaign, so the approved number holds
        dsl.select(DSL.field("pg_advisory_xact_lock(hashtext({0}))", Object.class, DSL.val("promo:" + campaignId))).fetch();
        Campaign campaign = campaigns.campaign(dsl, CampaignDef.Kind.PROMO_CODE, campaignId);
        CampaignDef.Promo promo = Objects.requireNonNull(campaign.definition().promo());
        if (promo.shared()) {
            throw conflict("Campaign " + campaignId + " has one code for everyone");
        }
        if (campaign.state() != Campaign.State.PUBLISHED) {
            throw conflict("Campaign " + campaignId + " is " + campaign.state() + "; publish it first");
        }
        long generated = generated(dsl, campaignId);
        if (generated + count > promo.codes()) {
            throw conflict("Campaign " + campaignId + " was approved for " + promo.codes() + " codes; " + generated + " exist already");
        }
        UUID batch = UuidV7.next(clock, random);
        dsl.insertInto(PROMO_BATCH)
                .set(PROMO_BATCH.BATCH_ID, batch)
                .set(PROMO_BATCH.CAMPAIGN_ID, campaignId)
                .set(PROMO_BATCH.CODES, count)
                .set(PROMO_BATCH.CREATED_BY, actor.id())
                .set(PROMO_BATCH.CREATED_AT, now())
                .execute();
        List<String> codes = new ArrayList<>(count);
        List<PromoCodeRecord> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String code = code();
            codes.add(code);
            PromoCodeRecord row = dsl.newRecord(PROMO_CODE);
            row.setCodeHash(hash(key, CampaignDef.normalized(code)));
            row.setCampaignId(campaignId);
            row.setBatchId(batch);
            rows.add(row);
            if (rows.size() == 1_000 || i == count - 1) {
                dsl.batchInsert(rows).execute();
                rows.clear();
            }
        }
        Events.of(clock, "promo_codes_generated").audit(actor).ref(campaignId).with("batch", batch).with("codes", count).record(dsl);
        return codes;
    }

    /**
     * Redeems a code for the player. Everything happens in the player's transaction: if the grant
     * is refused, the code is still good.
     *
     * @param platform the store platform the client reports, for campaigns that ask for one
     * @throws DomainException {@code NotFound} for a code that does not exist, the only answer that
     *     says a guess was wrong; {@code Conflict} for one that cannot be used now or any more
     */
    public Redemption redeem(PlayerTransaction tx, String code, @Nullable String platform) {
        DSLContext dsl = tx.dsl();
        String normalized = CampaignDef.normalized(code);
        if (!CampaignDef.CODE.matcher(normalized).matches()) {
            throw unknown();
        }
        Optional<Campaign> shared = campaigns.withCode(dsl, normalized);
        PromoCodeRecord single = null;
        Campaign campaign;
        if (shared.isPresent()) {
            campaign = shared.get();
        } else {
            single = key == null ? null : dsl.selectFrom(PROMO_CODE).where(PROMO_CODE.CODE_HASH.eq(hash(key, normalized))).forUpdate().fetchOne();
            if (single == null) {
                throw unknown();
            }
            if (single.getPlayerId() != null) {
                throw conflict(single.getPlayerId() == tx.playerId().value() ? "You already redeemed this code" : "This code was already used");
            }
            campaign = campaigns.campaign(dsl, CampaignDef.Kind.PROMO_CODE, single.getCampaignId());
        }
        CampaignDef def = campaign.definition();
        CampaignDef.Promo promo = Objects.requireNonNull(def.promo());
        if (!campaign.open(clock.instant())) {
            throw conflict("This code cannot be used now");
        }
        Account account = accounts.find(dsl, tx.playerId()).orElseThrow();
        if (!campaigns.eligible(dsl, def, account, platform)) {
            throw new DomainException(new DomainError.Forbidden("This code is not for your account"));
        }
        if (dsl.fetchCount(PROMO_REDEMPTION, PROMO_REDEMPTION.CAMPAIGN_ID.eq(def.id()),
                PROMO_REDEMPTION.PLAYER_ID.eq(tx.playerId().value())) >= promo.perPlayer()) {
            throw conflict(promo.shared() ? "You already redeemed this code" : "You cannot redeem more codes of this campaign");
        }
        if (promo.total() != null && !count(dsl, def.id(), promo.total())) {
            throw conflict("This code has been used up");
        }
        OffsetDateTime now = now();
        if (single != null) {
            single.setPlayerId(tx.playerId().value());
            single.setRedeemedAt(now);
            single.update();
        }
        long id = dsl.insertInto(PROMO_REDEMPTION)
                .set(PROMO_REDEMPTION.CAMPAIGN_ID, def.id())
                .set(PROMO_REDEMPTION.PLAYER_ID, tx.playerId().value())
                .set(PROMO_REDEMPTION.REGION_ID, (short) tx.playerId().region().value())
                .set(PROMO_REDEMPTION.CODE_HASH, single == null ? null : single.getCodeHash())
                .set(PROMO_REDEMPTION.REDEEMED_AT, now)
                .returningResult(PROMO_REDEMPTION.REDEMPTION_ID)
                .fetchSingle().value1();
        grants.grant(tx, campaign.grant("promo:" + def.id() + ":" + id));
        Events.of(clock, "promo_code_redeemed").player(tx).ref(def.id()).with("redemption_id", id).with("platform", platform).record(dsl);
        return new Redemption(id, def.id(), GrantLine.of(def.rewards()), now.toInstant());
    }

    /** Counts one redemption unless the total is reached. The row stays locked until the transaction ends. */
    private static boolean count(DSLContext dsl, String campaign, long total) {
        return dsl.insertInto(PROMO_COUNTER)
                .set(PROMO_COUNTER.CAMPAIGN_ID, campaign)
                .set(PROMO_COUNTER.REDEEMED, 1L)
                .onConflict(PROMO_COUNTER.CAMPAIGN_ID)
                .doUpdate().set(PROMO_COUNTER.REDEEMED, PROMO_COUNTER.REDEEMED.plus(1L))
                .where(PROMO_COUNTER.REDEEMED.lt(total))
                .execute() == 1;
    }

    public long generated(DSLContext dsl, String campaign) {
        return dsl.select(DSL.coalesce(DSL.sum(PROMO_BATCH.CODES), java.math.BigDecimal.ZERO)).from(PROMO_BATCH)
                .where(PROMO_BATCH.CAMPAIGN_ID.eq(campaign)).fetchSingle().value1().longValueExact();
    }

    public int redemptions(DSLContext dsl, String campaign) {
        return dsl.fetchCount(PROMO_REDEMPTION, PROMO_REDEMPTION.CAMPAIGN_ID.eq(campaign));
    }

    private String code() {
        StringBuilder code = new StringBuilder(LENGTH + LENGTH / GROUP);
        for (int i = 0; i < LENGTH; i++) {
            if (i > 0 && i % GROUP == 0) {
                code.append('-');
            }
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    private static String hash(byte[] key, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(code.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static DomainException unknown() {
        return new DomainException(new DomainError.NotFound("Promo code", "no such code"));
    }

    private static DomainException conflict(String message) {
        return new DomainException(new DomainError.Conflict(message));
    }
}
