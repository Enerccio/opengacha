package org.opengacha.audit;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import tools.jackson.databind.json.JsonMapper;

/**
 * A recorded event.
 *
 * @param id identifies it; receivers use it to drop repeats
 * @param position its place in the delivery order; null until the publisher has given it one
 * @param audit whether it is an operator's change, which is kept for good
 * @param data the details, a JSON object
 */
public record Event(long id, @Nullable Long position, String type, @Nullable PlayerId player, @Nullable RegionId region,
        @Nullable String actor, boolean audit, @Nullable String ref, String data, Instant at) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The form receivers get. Player IDs are text, since they do not fit a JavaScript number. */
    public Map<String, Object> json() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("id", id);
        if (position != null) {
            json.put("position", position);
        }
        json.put("type", type);
        json.put("at", at.toString());
        if (player != null) {
            json.put("player_id", String.valueOf(player.value()));
        }
        if (region != null) {
            json.put("region_id", region.value());
        }
        if (actor != null) {
            json.put("actor", actor);
        }
        if (audit) {
            json.put("audit", true);
        }
        if (ref != null) {
            json.put("ref", ref);
        }
        json.put("data", JSON.readTree(data));
        return json;
    }
}
