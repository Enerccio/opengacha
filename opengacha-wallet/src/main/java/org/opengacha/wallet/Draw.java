package org.opengacha.wallet;

import org.jspecify.annotations.Nullable;
import org.opengacha.common.value.Amount;
import org.opengacha.common.value.Money;

/** How much a spend took from one lot. */
public record Draw(long lotId, LotKind kind, Platform platform, @Nullable Money unitValue, Amount amount) {}
