package org.opengacha.admin;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;

/** A player in the admin directory. */
public record PlayerSummary(PlayerId id, String region, String accountClass, @Nullable String displayName, Instant createdAt) {}
