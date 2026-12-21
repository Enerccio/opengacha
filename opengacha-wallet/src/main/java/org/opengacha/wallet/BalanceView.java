package org.opengacha.wallet;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.value.Amount;

/**
 * A player's spendable balance of one currency.
 *
 * @param expiringSoon how much expires within the requested window
 * @param nextExpiry when the next lot expires; null if none does
 * @param debt what the player owes after a refund; the net balance is {@code amount - debt}
 */
public record BalanceView(
        CurrencyId currency, Amount amount, Amount paid, Amount free, Amount expiringSoon, @Nullable Instant nextExpiry,
        Amount debt) {}
