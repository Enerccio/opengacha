package org.opengacha.payments;

import java.util.List;
import java.util.UUID;
import org.opengacha.common.id.CurrencyId;

/**
 * What crediting a purchase did.
 *
 * @param replayed true if the purchase had been credited before: nothing changed now
 */
public record CreditOutcome(UUID purchaseId, String productId, int quantity, List<Line> lines, boolean replayed) {

    /**
     * @param granted what the purchase gave
     * @param debtPaid how much of it went to an open debt right away; 0 in a replay
     */
    public record Line(CurrencyId currency, boolean paid, long granted, long debtPaid) {}

    public CreditOutcome {
        lines = List.copyOf(lines);
    }
}
