package org.opengacha.config;

/**
 * A definition that is stored whole, as canonical JSON, one version at a time: imported as a
 * draft, approved by a second person, then published and frozen. The highest published version is
 * in force.
 */
public interface VersionedDocument {

    /** What the document defines; there is one version sequence per kind. */
    enum Kind {
        PRICE_CATALOG("price catalog"),
        JURISDICTION_POLICIES("jurisdiction policies"),
        DROP_TYPES("drop types");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    Kind kind();

    int version();

    /** The canonical JSON: what is stored, and what the content hash covers. */
    String canonical();

    default String contentHash() {
        return ContentHash.sha256(canonical());
    }
}
