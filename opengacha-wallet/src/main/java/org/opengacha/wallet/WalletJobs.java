package org.opengacha.wallet;

import static org.opengacha.persistence.jooq.Tables.CURRENCY_LOT;
import static org.opengacha.persistence.jooq.Tables.CURRENCY_SCOPE_END;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.TransactionRunner;

/**
 * Wallet work that spans players: lot expiry and currency scope ends. Each player is processed in
 * a transaction of their own, and every step is idempotent, so a job can be stopped, rerun, or run
 * on several servers at once.
 */
public final class WalletJobs {

    private final Wallet wallet;
    private final TransactionRunner runner;
    private final Clock clock;

    public WalletJobs(Wallet wallet, TransactionRunner runner, Clock clock) {
        this.wallet = Objects.requireNonNull(wallet, "wallet");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Expires lots past their expiry for up to {@code maxPlayers} players.
     *
     * @return the number of players processed; less than {@code maxPlayers} means none are left
     */
    public int expireDue(int maxPlayers) {
        List<Long> players = runner.inTransaction(dsl -> dsl.selectDistinct(CURRENCY_LOT.PLAYER_ID)
                .from(CURRENCY_LOT)
                .where(CURRENCY_LOT.REMAINING.gt(0L), CURRENCY_LOT.EXPIRES_AT.le(Wallet.at(clock.instant())))
                .limit(maxPlayers)
                .fetch(CURRENCY_LOT.PLAYER_ID));
        for (Long player : players) {
            runner.inPlayerTransaction(new PlayerId(player), wallet::expire);
        }
        return players.size();
    }

    /** What {@link #endScope} did. */
    public record ScopeEndReport(CurrencyId currency, RegionId region, int players, boolean alreadyEnded) {}

    /**
     * Ends a scoped currency's scope in a region, then applies its {@code on_scope_end} to every
     * player there who holds it (design §8.1). Ending it again resumes the work: players already
     * processed have nothing left. Grants of the currency in that region fail from now on.
     */
    public ScopeEndReport endScope(CurrencyId currency, RegionId region, Actor actor, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new DomainException(new DomainError.Validation("reason", "A reason is required"));
        }
        boolean alreadyEnded = runner.inTransaction(dsl -> {
            CurrencyRules rules = Wallet.rules(dsl, currency);
            if (rules.global()) {
                throw new DomainException(new DomainError.Validation("currency", currency + " is global: its scope never ends"));
            }
            return dsl.insertInto(CURRENCY_SCOPE_END)
                    .set(CURRENCY_SCOPE_END.CURRENCY_ID, currency.value())
                    .set(CURRENCY_SCOPE_END.REGION_ID, (short) region.value())
                    .set(CURRENCY_SCOPE_END.ENDED_AT, Wallet.at(clock.instant()))
                    .set(CURRENCY_SCOPE_END.REASON, reason.strip())
                    .set(CURRENCY_SCOPE_END.ENDED_BY, actor.id())
                    .onConflictDoNothing()
                    .execute() == 0;
        });
        List<Long> players = runner.inTransaction(dsl -> dsl.selectDistinct(CURRENCY_LOT.PLAYER_ID)
                .from(CURRENCY_LOT)
                .where(CURRENCY_LOT.CURRENCY_ID.eq(currency.value()),
                        CURRENCY_LOT.REGION_ID.eq((short) region.value()),
                        CURRENCY_LOT.REMAINING.gt(0L))
                .orderBy(CURRENCY_LOT.PLAYER_ID)
                .fetch(CURRENCY_LOT.PLAYER_ID));
        for (Long player : players) {
            runner.inPlayerTransaction(new PlayerId(player), tx -> wallet.endScope(tx, currency));
        }
        return new ScopeEndReport(currency, region, players.size(), alreadyEnded);
    }
}
