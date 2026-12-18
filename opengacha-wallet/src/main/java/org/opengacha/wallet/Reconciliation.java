package org.opengacha.wallet;

import static org.opengacha.persistence.jooq.Tables.BALANCE;
import static org.opengacha.persistence.jooq.Tables.LEDGER;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.persistence.PlayerTransaction;

/**
 * Checks the wallet invariant (design §5.2): for every player and currency, the lots' remaining
 * amounts, the cached balance and the sum of ledger deltas agree. Run it nightly and alert on any
 * mismatch.
 */
public final class Reconciliation {

    /** A player and currency whose three totals disagree. */
    public record Mismatch(PlayerId player, CurrencyId currency, long lots, long balance, long ledger) {}

    private final Clock clock;

    public Reconciliation(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Every mismatch, ordered by player and currency. */
    public List<Mismatch> check(DSLContext dsl) {
        return check(dsl, null);
    }

    /** The mismatches of one player, or of everyone if {@code player} is null. */
    public List<Mismatch> check(DSLContext dsl, @Nullable PlayerId player) {
        String where = player == null ? "" : " where player_id = ?";
        List<Object> bindings = new ArrayList<>();
        if (player != null) {
            for (int i = 0; i < 3; i++) {
                bindings.add(player.value());
            }
        }
        String sql = """
                with l as (select player_id, currency_id, sum(remaining) as total from currency_lot%1$s group by 1, 2),
                     g as (select player_id, currency_id, sum(delta) as total from ledger%1$s group by 1, 2),
                     b as (select player_id, currency_id, amount as total from balance%1$s)
                select coalesce(l.player_id, g.player_id, b.player_id) as player_id,
                       coalesce(l.currency_id, g.currency_id, b.currency_id) as currency_id,
                       coalesce(l.total, 0) as lots, coalesce(b.total, 0) as balance, coalesce(g.total, 0) as ledger
                from l
                full join g on l.player_id = g.player_id and l.currency_id = g.currency_id
                full join b on coalesce(l.player_id, g.player_id) = b.player_id
                           and coalesce(l.currency_id, g.currency_id) = b.currency_id
                where coalesce(l.total, 0) <> coalesce(b.total, 0) or coalesce(b.total, 0) <> coalesce(g.total, 0)
                order by 1, 2
                """.formatted(where);
        return dsl.fetch(sql, bindings.toArray()).map(row -> new Mismatch(
                new PlayerId(row.get("player_id", Long.class)),
                new CurrencyId(row.get("currency_id", String.class)),
                row.get("lots", Long.class),
                row.get("balance", Long.class),
                row.get("ledger", Long.class)));
    }

    /**
     * Rebuilds the player's cached balances from the ledger, which is the source of truth.
     *
     * @return the number of balances that changed
     */
    public int rebuildBalances(PlayerTransaction tx) {
        DSLContext dsl = tx.dsl();
        PlayerId player = tx.playerId();
        int changed = 0;
        var sums = dsl.select(LEDGER.CURRENCY_ID, org.jooq.impl.DSL.sum(LEDGER.DELTA))
                .from(LEDGER)
                .where(LEDGER.PLAYER_ID.eq(player.value()))
                .groupBy(LEDGER.CURRENCY_ID)
                .fetch();
        for (var sum : sums) {
            long total = sum.value2().longValueExact();
            Long cached = dsl.select(BALANCE.AMOUNT).from(BALANCE)
                    .where(BALANCE.PLAYER_ID.eq(player.value()), BALANCE.CURRENCY_ID.eq(sum.value1()))
                    .fetchOne(BALANCE.AMOUNT);
            if (cached == null || cached != total) {
                Wallet.setBalance(dsl, player, new CurrencyId(sum.value1()), total, clock.instant());
                changed++;
            }
        }
        return changed;
    }
}
