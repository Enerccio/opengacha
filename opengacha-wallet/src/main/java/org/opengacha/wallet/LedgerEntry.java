package org.opengacha.wallet;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.common.id.TxnId;

/**
 * One row of the append-only ledger (design §5.1).
 *
 * @param overflowAmount the part of a grant above the cap, which was converted or discarded
 */
public record LedgerEntry(
        long entryId,
        TxnId txn,
        PlayerId player,
        CurrencyId currency,
        long delta,
        long balanceAfter,
        LedgerReason reason,
        SourceType sourceType,
        SourceRef sourceRef,
        @Nullable Long overflowAmount,
        @Nullable OverflowAction overflowAction,
        Instant createdAt) {}
