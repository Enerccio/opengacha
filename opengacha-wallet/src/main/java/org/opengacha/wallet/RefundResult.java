package org.opengacha.wallet;

import java.util.List;
import org.opengacha.common.id.CurrencyId;

/**
 * What taking back a purchase's currency did.
 *
 * @param lines one per currency the purchase granted
 * @param coveredDebt whether part of the purchase had paid down an earlier debt
 */
public record RefundResult(List<Line> lines, boolean coveredDebt) {

    /**
     * @param removed what was still unspent, now removed
     * @param spent what was already spent; currency that expired or ended with its scope is not
     *     counted, since the player got nothing for it
     */
    public record Line(CurrencyId currency, long removed, long spent) {}

    public RefundResult {
        lines = List.copyOf(lines);
    }
}
