package org.opengacha.admin;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A versioned catalog entry and where it is in its lifecycle: a rate table, banner or shop version.
 *
 * @param version the version; 0 for banners, which are not versioned
 * @param detail what it is about, such as a banner's type and rate table
 */
public record VersionSummary(
        String id,
        int version,
        String state,
        String detail,
        String authoredBy,
        Instant authoredAt,
        @Nullable String approvedBy,
        @Nullable Instant approvedAt,
        @Nullable String publishedBy,
        @Nullable Instant publishedAt) {}
