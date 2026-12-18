package org.opengacha.engine.run;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.opengacha.engine.PityState;
import org.opengacha.engine.event.PullEvent;
import org.opengacha.engine.rules.Grant;

/**
 * One roll and what followed from it: the event, the rule grants, the pity state of its pool before
 * and after, and the secondary rolls it triggered, in order.
 */
public record PullRecord(
        PullEvent event, List<Grant> grants, PityState pityBefore, PityState pityAfter, List<PullRecord> secondary) {

    public PullRecord {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(pityBefore, "pityBefore");
        Objects.requireNonNull(pityAfter, "pityAfter");
        grants = List.copyOf(grants);
        secondary = List.copyOf(secondary);
    }

    /** This record and every secondary record below it, depth first. */
    public List<PullRecord> flatten() {
        List<PullRecord> all = new ArrayList<>();
        all.add(this);
        secondary.forEach(child -> all.addAll(child.flatten()));
        return all;
    }

    /** The grants of this record and of every secondary record below it. */
    public List<Grant> allGrants() {
        return flatten().stream().flatMap(record -> record.grants().stream()).toList();
    }
}
