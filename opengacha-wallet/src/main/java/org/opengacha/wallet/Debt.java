package org.opengacha.wallet;

import java.time.Instant;
import java.util.Set;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.value.Amount;

/** An open debt: refunded currency the player had already spent. */
public record Debt(CurrencyId currency, Amount owed, Set<LotKind> coveredBy, Set<DebtBlock> blocks, Instant since) {

    public Debt {
        coveredBy = Set.copyOf(coveredBy);
        blocks = Set.copyOf(blocks);
    }
}
