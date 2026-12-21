package org.opengacha.payments;

import java.time.Instant;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.wallet.LedgerReason;
import org.opengacha.wallet.SourceType;

/**
 * One thing a purchase's currency was used for.
 *
 * @param pulls how many pulls that was, main and secondary, if it paid for pulls; else 0
 */
public record LotUse(CurrencyId currency, long amount, LedgerReason reason, SourceType sourceType, String sourceRef, int pulls, Instant at) {}
