package org.opengacha.rewards;

import static org.opengacha.persistence.jooq.Tables.REWARD_DROP;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.audit.Events;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.id.UuidV7;
import org.opengacha.common.random.RandomSource;
import org.opengacha.config.CampaignDef;
import org.opengacha.config.DropTypesDef;
import org.opengacha.config.DropTypesDef.DropType;
import org.opengacha.config.DropTypesDef.OnAbandon;
import org.opengacha.config.VersionedDocument.Kind;
import org.opengacha.persistence.PlayerTransaction;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.jooq.tables.records.RewardDropRecord;
import org.opengacha.rewards.DropView.State;

/**
 * Chests and world drops (design §11.1 to §11.3). What is inside is rolled and stored when the
 * chest opens, so cancelling and trying again gives the same. From then on the drop is a record the
 * player owns: leaving, a crash or a despawn only closes it the way its type says, and never loses it
 * by accident.
 */
public final class Drops {

    private static final Actor SYSTEM = new Actor("system");
    private static final Duration RETRY = Duration.ofHours(1);

    private final TransactionRunner runner;
    private final Clock clock;
    private final RandomSource random;
    private final CatalogDocuments documents;
    private final Grants grants;
    private final Mailbox mailbox;

    public Drops(TransactionRunner runner, Clock clock, RandomSource random, CatalogDocuments documents, Grants grants, Mailbox mailbox) {
        this.runner = runner;
        this.clock = clock;
        this.random = random;
        this.documents = documents;
        this.grants = grants;
        this.mailbox = mailbox;
    }

    /**
     * Opens a chest or drops something for a player. The same source and reference (say, the chest's
     * ID) always return the first result, whatever happened to it since.
     *
     * @param source the grant source whose policy limits what is inside
     * @param contents what is inside, for types without {@code loot}; empty for those with it
     */
    public DropView open(PlayerTransaction tx, String source, SourceRef ref, String type, List<GrantLine> contents, Actor actor) {
        DSLContext dsl = tx.dsl();
        RewardDropRecord earlier = dsl.selectFrom(REWARD_DROP).where(REWARD_DROP.PLAYER_ID.eq(tx.playerId().value()),
                REWARD_DROP.SOURCE_ID.eq(source), REWARD_DROP.SOURCE_REF.eq(ref.value())).fetchOne();
        if (earlier != null) {
            if (!earlier.getTypeId().equals(type) || !contents.isEmpty() && !contents.equals(Db.read(earlier.getContents()))) {
                throw Db.conflict("Drop " + ref + " was already opened as something else");
            }
            return view(earlier);
        }
        DropTypesDef types = documents.dropTypes(dsl).orElseThrow(() -> Db.notFound("Drop type", type));
        DropType def = types.type(type).orElseThrow(() -> Db.notFound("Drop type", type));
        if (def.loot().isEmpty() == contents.isEmpty()) {
            throw Db.invalid("items", def.loot().isEmpty() ? "say what is inside: drop type " + type + " has no loot of its own"
                    : "drop type " + type + " rolls its own loot");
        }
        List<GrantLine> lines = def.loot().isEmpty() ? contents : GrantLine.of(roll(def).rewards());
        grants.check(dsl, new GrantRequest(source, ref, lines, actor, null, null, null));
        RewardDropRecord row = dsl.newRecord(REWARD_DROP);
        row.setDropId(UuidV7.next(clock, random));
        row.setPlayerId(tx.playerId().value());
        row.setRegionId((short) tx.playerId().region().value());
        row.setSourceId(source);
        row.setSourceRef(ref.value());
        row.setTypeId(type);
        row.setTypesVersion(types.version());
        row.setContents(Db.write(lines));
        row.setState(State.OPEN.name());
        row.setOnAbandon(def.onAbandon().name());
        row.setOpenedAt(Db.now(clock));
        row.setAbandonAt(def.abandonAfter() == null ? null : Db.at(clock.instant().plus(def.abandonAfter())));
        row.insert();
        Events.of(clock, "drop_opened").player(tx).by(actor).ref(row.getDropId()).with("source", source).with("source_ref", ref)
                .with("drop_type", type).with("items", Db.items(lines)).record(dsl);
        return view(row);
    }

    private DropTypesDef.Loot roll(DropType type) {
        int left = random.nextInt(type.totalWeight());
        for (DropTypesDef.Loot loot : type.loot()) {
            left -= loot.weight();
            if (left < 0) {
                return loot;
            }
        }
        throw new IllegalStateException("Weights of " + type.id() + " do not add up");
    }

    /**
     * Picks a drop up, for the game service that opened it and checked the player is near. A closed
     * drop stays as it is.
     */
    public DropView claim(PlayerTransaction tx, UUID id, String source) {
        return claim(tx, own(row(tx, id), source), new Actor(source));
    }

    private DropView claim(PlayerTransaction tx, RewardDropRecord row, Actor actor) {
        if (row.getState().equals(State.OPEN.name())) {
            collect(tx, row, actor, "drop_claimed");
        }
        return view(row);
    }

    /** Picks a drop up on the word of the player's client, if its type allows that. */
    public DropView claimByPlayer(PlayerTransaction tx, UUID id) {
        RewardDropRecord row = row(tx, id);
        if (!type(tx.dsl(), row).playerClaim()) {
            throw Db.forbidden("This drop is picked up in the game world");
        }
        return claim(tx, row, new Actor("player:" + tx.playerId()));
    }

    /** The player left it behind (teleport, scene unload, leaving the instance): does what its type says. */
    public DropView abandon(PlayerTransaction tx, UUID id, String source) {
        return abandon(tx, own(row(tx, id), source), new Actor(source));
    }

    private DropView abandon(PlayerTransaction tx, RewardDropRecord row, Actor actor) {
        if (row.getState().equals(State.OPEN.name())) {
            close(tx, row, actor);
        }
        return view(row);
    }

    /**
     * Delivers what an earlier session left behind, when a player logs in. Drops that would expire
     * are left alone, since the player may still get back to them.
     */
    public int recover(PlayerTransaction tx) {
        var open = tx.dsl().selectFrom(REWARD_DROP).where(REWARD_DROP.PLAYER_ID.eq(tx.playerId().value()), REWARD_DROP.STATE.eq(State.OPEN.name()),
                REWARD_DROP.ON_ABANDON.in(OnAbandon.AUTO_COLLECT.name(), OnAbandon.MAIL.name())).orderBy(REWARD_DROP.OPENED_AT).fetch();
        open.forEach(row -> close(tx, row, SYSTEM));
        return open.size();
    }

    /**
     * Closes drops nobody came back for. One that cannot be delivered now, for instance because of a
     * daily limit, is reported and tried again in an hour.
     *
     * @return the number of drops looked at; less than {@code max} means none are left
     */
    public int sweep(int max, BiConsumer<UUID, RuntimeException> onFailure) {
        var due = runner.inTransaction(dsl -> dsl.select(REWARD_DROP.DROP_ID, REWARD_DROP.PLAYER_ID).from(REWARD_DROP)
                .where(REWARD_DROP.STATE.eq(State.OPEN.name()), REWARD_DROP.ABANDON_AT.le(Db.now(clock)))
                .orderBy(REWARD_DROP.ABANDON_AT).limit(max).fetch());
        for (var row : due) {
            UUID id = row.value1();
            PlayerId player = new PlayerId(row.value2());
            try {
                runner.inPlayerTransaction(player, tx -> abandon(tx, row(tx, id), SYSTEM));
            } catch (RuntimeException e) {
                onFailure.accept(id, e);
                runner.inPlayerTransaction(player, tx -> tx.dsl().update(REWARD_DROP)
                        .set(REWARD_DROP.ABANDON_AT, Db.at(clock.instant().plus(RETRY)))
                        .where(REWARD_DROP.DROP_ID.eq(id), REWARD_DROP.STATE.eq(State.OPEN.name())).execute());
            }
        }
        return due.size();
    }

    /** The player's drops still waiting, oldest first, for the game to show again. */
    public List<DropView> open(DSLContext dsl, PlayerId player) {
        return dsl.selectFrom(REWARD_DROP).where(REWARD_DROP.PLAYER_ID.eq(player.value()), REWARD_DROP.STATE.eq(State.OPEN.name()))
                .orderBy(REWARD_DROP.OPENED_AT).fetch(Drops::view);
    }

    /** All of a player's drops, newest first. */
    public List<DropView> history(DSLContext dsl, PlayerId player, int limit) {
        return dsl.selectFrom(REWARD_DROP).where(REWARD_DROP.PLAYER_ID.eq(player.value()))
                .orderBy(REWARD_DROP.OPENED_AT.desc()).limit(limit).fetch(Drops::view);
    }

    private void close(PlayerTransaction tx, RewardDropRecord row, Actor actor) {
        switch (OnAbandon.valueOf(row.getOnAbandon())) {
            case AUTO_COLLECT -> collect(tx, row, actor, "drop_collected");
            case MAIL -> {
                CampaignDef.Mail text = java.util.Objects.requireNonNull(type(tx.dsl(), row).mail());
                row.setMailId(mailbox.send(tx, new MailRequest(grant(row), text.title(), text.body(), null)));
                finish(tx, row, State.MAILED, actor, "drop_mailed");
            }
            case EXPIRE -> finish(tx, row, State.EXPIRED, actor, "drop_expired");
            case PERSIST -> {
                // stays where it is
            }
        }
    }

    /** @param event claimed if somebody picked it up, collected if it was left behind */
    private void collect(PlayerTransaction tx, RewardDropRecord row, Actor actor, String event) {
        row.setGrantId(grants.grant(tx, grant(row)).grantId());
        finish(tx, row, State.CLAIMED, actor, event);
    }

    private static GrantRequest grant(RewardDropRecord row) {
        String source = row.getSourceId();
        return new GrantRequest(source, new SourceRef("drop:" + row.getDropId()), Db.read(row.getContents()), new Actor(source), null, null, null);
    }

    private void finish(PlayerTransaction tx, RewardDropRecord row, State state, Actor actor, String event) {
        row.setState(state.name());
        row.setClosedAt(Db.now(clock));
        row.setClosedBy(actor.id());
        row.update();
        Events.of(clock, event).player(tx).by(actor).ref(row.getDropId()).with("drop_type", row.getTypeId()).record(tx.dsl());
    }

    /** The type as it was when the drop opened. */
    private DropType type(DSLContext dsl, RewardDropRecord row) {
        return ((DropTypesDef) documents.version(dsl, Kind.DROP_TYPES, row.getTypesVersion())).type(row.getTypeId()).orElseThrow();
    }

    private static RewardDropRecord row(PlayerTransaction tx, UUID id) {
        @Nullable RewardDropRecord row = tx.dsl().selectFrom(REWARD_DROP)
                .where(REWARD_DROP.DROP_ID.eq(id), REWARD_DROP.PLAYER_ID.eq(tx.playerId().value())).fetchOne();
        if (row == null) {
            throw Db.notFound("Drop", id);
        }
        return row;
    }

    /** A service only touches the drops it opened. */
    private static RewardDropRecord own(RewardDropRecord row, String source) {
        if (!row.getSourceId().equals(source)) {
            throw Db.notFound("Drop", row.getDropId());
        }
        return row;
    }

    private static DropView view(RewardDropRecord row) {
        return new DropView(row.getDropId(), row.getTypeId(), State.valueOf(row.getState()), Db.read(row.getContents()),
                OnAbandon.valueOf(row.getOnAbandon()), row.getOpenedAt().toInstant(), Db.instant(row.getAbandonAt()), Db.instant(row.getClosedAt()));
    }
}
