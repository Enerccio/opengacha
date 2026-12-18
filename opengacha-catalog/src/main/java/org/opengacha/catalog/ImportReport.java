package org.opengacha.catalog;

import java.util.List;

/** What an import changed, as lines such as {@code "item char_aria"} or {@code "rate table limited_char v2"}. */
public record ImportReport(List<String> created, List<String> updated, List<String> unchanged, List<String> deprecated) {

    public ImportReport {
        created = List.copyOf(created);
        updated = List.copyOf(updated);
        unchanged = List.copyOf(unchanged);
        deprecated = List.copyOf(deprecated);
    }
}
