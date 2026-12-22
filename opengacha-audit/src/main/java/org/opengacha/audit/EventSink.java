package org.opengacha.audit;

import java.time.Duration;
import java.util.List;

/** Something that receives events, such as an analytics pipeline. */
public interface EventSink {

    /** Its name, under which its progress is stored. Renaming a sink makes it a new one. */
    String name();

    /** Whether it wants this type of event. The others are skipped, not kept for later. */
    default boolean accepts(String type) {
        return true;
    }

    /**
     * The longest a delivery takes. After half as long again, another server assumes that this one
     * died and delivers the same events.
     */
    default Duration timeout() {
        return Duration.ofMinutes(2);
    }

    /**
     * Delivers events, in order. Returning means they arrived; throwing means none of them count,
     * and the same ones come again later. So a receiver can see an event more than once, and must
     * go by its ID.
     */
    void deliver(List<Event> events) throws Exception;
}
