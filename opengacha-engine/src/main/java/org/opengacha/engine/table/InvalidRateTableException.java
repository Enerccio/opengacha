package org.opengacha.engine.table;

import java.util.List;
import org.opengacha.common.id.RateTableId;

/** A rate table that can't be used. Lists every problem found, each naming where it is. */
public class InvalidRateTableException extends IllegalArgumentException {

    private final RateTableId table;
    private final List<String> problems;

    public InvalidRateTableException(RateTableId table, List<String> problems) {
        super("Rate table " + table + " is invalid:\n - " + String.join("\n - ", problems));
        this.table = table;
        this.problems = List.copyOf(problems);
    }

    public RateTableId table() {
        return table;
    }

    public List<String> problems() {
        return problems;
    }
}
