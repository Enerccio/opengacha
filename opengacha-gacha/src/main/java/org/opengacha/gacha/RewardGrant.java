package org.opengacha.gacha;

import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;

/** Something a pull's reward rules granted, and the rule that granted it. */
public record RewardGrant(String rule, @Nullable CurrencyId currency, @Nullable ItemId item, long amount) {}
