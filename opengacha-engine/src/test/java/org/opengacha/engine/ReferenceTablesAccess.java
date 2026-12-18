package org.opengacha.engine;

import java.util.List;
import org.opengacha.engine.table.RateTable;

/** Lets tests in other packages build the reference tables. */
public final class ReferenceTablesAccess {

    private ReferenceTablesAccess() {}

    public static List<RateTable> all() {
        return ReferenceTables.all();
    }
}
