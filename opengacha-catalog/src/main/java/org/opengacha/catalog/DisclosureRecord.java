package org.opengacha.catalog;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.VersionRef;

/**
 * The odds disclosure that was in effect for a banner in a region from {@code from} until
 * {@code until} (null: still in effect, or the latest scheduled).
 */
public record DisclosureRecord(long bindingId, VersionRef rateTable, String contentHash, Instant from,
        @Nullable Instant until, String json, String markdown) {}
