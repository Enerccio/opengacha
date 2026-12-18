package org.opengacha.simulator;

import java.util.List;
import org.opengacha.common.id.RateTableId;

/**
 * A secondary roll table, per main pull: how often it is triggered, and the long-run chance per
 * main pull of each of its items (P(trigger) × P(item in the secondary table)).
 */
public record SecondaryRate(RateTableId table, double triggerRate, List<ItemRate> items) {

    public SecondaryRate {
        items = List.copyOf(items);
    }
}
