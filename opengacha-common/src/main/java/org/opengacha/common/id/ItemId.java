package org.opengacha.common.id;

/** Catalog identifier of a character, weapon or other item. */
public record ItemId(String value) {

    public ItemId {
        Slugs.require(value, "Item ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
