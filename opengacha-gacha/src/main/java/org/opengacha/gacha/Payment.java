package org.opengacha.gacha;

import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.value.Amount;
import org.opengacha.wallet.SpendResult;

/**
 * How part of a batch was paid: {@code pulls} pulls with one cost option.
 *
 * @param spend the wallet spend, with its lots and paid/free split
 */
public record Payment(CurrencyId currency, Amount perPull, int pulls, SpendResult spend) {}
