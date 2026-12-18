package org.opengacha.common.id;

/** Catalog identifier of an item pool such as {@code pool_standard_5}. */
public record PoolId(String value) {

    public PoolId {
        Slugs.require(value, "Pool ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
