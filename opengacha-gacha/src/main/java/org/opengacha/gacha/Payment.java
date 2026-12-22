package org.opengacha.gacha;

import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.value.Amount;
import org.opengacha.pricing.MoneyEstimate;
import org.opengacha.wallet.SpendResult;

/**
 * How part of a batch was paid: {@code pulls} pulls with one cost option.
 *
 * @param spend the wallet spend, with its lots and paid/free split
 * @param estimate what these pulls are worth in money, if the player is shown it
 */
public record Payment(CurrencyId currency, Amount perPull, int pulls, SpendResult spend, @Nullable MoneyEstimate estimate) {}
