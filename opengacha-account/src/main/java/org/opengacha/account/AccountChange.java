package org.opengacha.account;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** One entry of an account's audit log. */
public record AccountChange(String field, @Nullable String oldValue, @Nullable String newValue, String reason,
        String changedBy, Instant changedAt) {}
