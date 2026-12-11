package org.nevermute.android;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** A disposable observation; it is never written to the post repository. */
final class SwarmStatusSnapshot {
    private static final long MAX_AGE_MS = 15_000;
    private final String postId, infohash;
    private final long controllerEpoch, sessionEpoch;
    private final Object engine;
    private final JsonObject observation;

    SwarmStatusSnapshot(String postId, String infohash, long controllerEpoch, Object engine, long sessionEpoch, JsonObject observation) {
        this.postId = postId; this.infohash = infohash; this.controllerEpoch = controllerEpoch;
        this.engine = engine; this.sessionEpoch = sessionEpoch; this.observation = observation.deepCopy();
    }

    JsonObject forDelivery(String currentHash, long currentControllerEpoch, Object currentEngine,
            long currentSessionEpoch, boolean paused, long now) {
        if (paused) return unavailable(postId, infohash, "paused", now);
        if (currentHash == null) return unavailable(postId, infohash, "post_missing", now);
        if (!infohash.equals(currentHash)) return unavailable(postId, currentHash, "infohash_changed", now);
        if (currentControllerEpoch != controllerEpoch) return unavailable(postId, infohash, "session_changed", now);
        if (currentEngine != engine || currentSessionEpoch != sessionEpoch)
            return unavailable(postId, infohash, "session_changed", now);
        if (!bool(observation, "status_available")) return unavailable(postId, infohash, text(observation, "reason", "unavailable"), now);
        if (engine == null) return unavailable(postId, infohash, "session_inactive", now);
        long sampled = number(observation, "sampled_at"), seeds = number(observation, "connected_seeds"), peers = number(observation, "connected_peers");
        if (sampled < 0 || sampled > now + 1000 || now - sampled > MAX_AGE_MS || seeds < 0 || peers < 0
                || !isBoolean(observation, "local_seeding")) return unavailable(postId, infohash, "stale_or_invalid_sample", now);
        JsonObject result = observation.deepCopy();
        result.addProperty("post_id", postId); result.addProperty("infohash", infohash); result.addProperty("source", "local_session");
        return result;
    }

    static JsonObject unavailable(String postId, String infohash, String reason, long now) {
        JsonObject result = new JsonObject(); result.addProperty("post_id", postId); result.addProperty("infohash", infohash);
        result.addProperty("source", "local_session"); result.addProperty("status_available", false);
        result.addProperty("reason", reason); result.addProperty("sampled_at", now);
        // No observed counts: an inactive session is not evidence that the swarm has zero seeds.
        return result;
    }

    static long number(JsonObject object, String key) {
        try {
            JsonElement value = object.get(key);
            return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                    && value.toString().matches("[0-9]+") ? Long.parseLong(value.toString()) : -1;
        } catch (RuntimeException ex) { return -1; }
    }
    private static boolean isBoolean(JsonObject object, String key) {
        JsonElement value = object.get(key); return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
    }
    private static boolean bool(JsonObject object, String key) { return isBoolean(object, key) && object.get(key).getAsBoolean(); }
    private static String text(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key); return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : fallback;
    }
}
