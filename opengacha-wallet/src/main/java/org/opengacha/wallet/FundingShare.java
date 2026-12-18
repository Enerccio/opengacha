package org.opengacha.wallet;

import org.opengacha.common.id.FundingSource;
import org.opengacha.common.value.Amount;

/**
 * Part of a spend, by funding source: {@code <currency>_paid} and {@code <currency>_free} for a
 * premium currency, the currency ID otherwise. Pull events carry these (design §8.2).
 */
public record FundingShare(FundingSource source, Amount amount) {}
