package org.opengacha.common.id;

/** Catalog identifier of an item category such as {@code character} or {@code weapon}. */
public record CategoryId(String value) {

    public CategoryId {
        Slugs.require(value, "Category ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
