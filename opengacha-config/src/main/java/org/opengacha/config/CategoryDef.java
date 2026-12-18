package org.opengacha.config;

import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CategoryId;
import org.opengacha.config.yaml.Location;

/**
 * An item category. {@code acquisition} names its acquisition rules, which the inventory step
 * reads; here it is only recorded.
 */
public record CategoryDef(CategoryId id, @Nullable String acquisition, Location location) {}
