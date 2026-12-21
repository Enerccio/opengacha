package org.opengacha.wallet;

import java.util.List;
import org.opengacha.common.id.TxnId;
import org.opengacha.common.value.Amount;

/**
 * What a grant did: the grant's own entry first, then any conversion of an overflow.
 *
 * @param debtPaid how much of it went straight to paying down a debt
 * @param replayed true if this source had already granted the currency; nothing changed now
 */
public record GrantResult(TxnId txn, List<LedgerEntry> entries, Amount debtPaid, boolean replayed) {

    public GrantResult {
        entries = List.copyOf(entries);
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("A grant has at least one entry");
        }
    }

    /** How much of the requested currency the player received. */
    public Amount granted() {
        return new Amount(entries.getFirst().delta());
    }

    /** How much went over the cap. */
    public Amount overflow() {
        Long overflow = entries.getFirst().overflowAmount();
        return overflow == null ? Amount.ZERO : new Amount(overflow);
    }

    /** Entries crediting other currencies, from converting the overflow. */
    public List<LedgerEntry> conversions() {
        return entries.subList(1, entries.size());
    }
}
