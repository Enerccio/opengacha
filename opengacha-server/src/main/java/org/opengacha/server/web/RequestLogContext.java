package org.opengacha.server.web;

import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.slf4j.MDC;

/**
 * Values attached to every log line of the current request. {@link RequestLogContextFilter} sets
 * the request ID and clears everything when the request ends.
 */
public final class RequestLogContext {

    public static final String REQUEST_ID = "requestId";
    public static final String PLAYER_ID = "playerId";

    private RequestLogContext() {}

    /** The current request's ID, or null outside a request. */
    public static @Nullable String requestId() {
        return MDC.get(REQUEST_ID);
    }

    /** Call once the request's player is known (after authentication). */
    public static void player(PlayerId playerId) {
        MDC.put(PLAYER_ID, playerId.toString());
    }
}
