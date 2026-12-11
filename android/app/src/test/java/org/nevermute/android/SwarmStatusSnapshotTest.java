package org.nevermute.android;

import com.google.gson.JsonObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class SwarmStatusSnapshotTest {
    private final Object engine = new Object();
    private static final long NOW = 100_000;
    private static final String HASH = "a".repeat(64);

    @Test public void activeSnapshotKeepsObservedRemoteCountsAndLocalSeedSeparate() {
        JsonObject result = sample(active()).forDelivery(HASH, 3, engine, 7, false, NOW);
        assertTrue(result.get("status_available").getAsBoolean());
        assertEquals(2, result.get("connected_seeds").getAsInt());
        assertEquals(5, result.get("connected_peers").getAsInt());
        assertTrue(result.get("local_seeding").getAsBoolean());
        assertEquals("local_session", result.get("source").getAsString());
        assertFalse(result.has("global_seeders"));
    }

    @Test public void noRemoteSeedCanStillHaveOneLocalSeed() {
        JsonObject observation = active(); observation.addProperty("connected_seeds", 0); observation.addProperty("connected_peers", 0);
        JsonObject result = sample(observation).forDelivery(HASH, 3, engine, 7, false, NOW);
        assertTrue(result.get("status_available").getAsBoolean()); assertEquals(0, result.get("connected_seeds").getAsInt());
        assertTrue(result.get("local_seeding").getAsBoolean());
    }

    @Test public void pauseBetweenSamplingAndDeliveryRemovesAllCounts() {
        unavailable(sample(active()).forDelivery(HASH, 3, engine, 7, true, NOW), "paused");
    }

    @Test public void stopRestartOrControllerEpochChangeInvalidatesPendingSample() {
        unavailable(sample(active()).forDelivery(HASH, 4, engine, 7, false, NOW), "session_changed");
        unavailable(sample(active()).forDelivery(HASH, 3, new Object(), 7, false, NOW), "session_changed");
        unavailable(sample(active()).forDelivery(HASH, 3, engine, 8, false, NOW), "session_changed");
        unavailable(sample(active()).forDelivery(HASH, 3, null, 0, false, NOW), "session_changed");
    }

    @Test public void changedOrRemovedPostDoesNotReuseOldTorrentCounts() {
        unavailable(sample(active()).forDelivery("b".repeat(64), 3, engine, 7, false, NOW), "infohash_changed");
        unavailable(sample(active()).forDelivery(null, 3, engine, 7, false, NOW), "post_missing");
    }

    @Test public void inactiveSessionIsUnknownRatherThanZeroSeeds() {
        JsonObject raw = SwarmStatusSnapshot.unavailable("post", HASH, "session_inactive", NOW);
        // Even an engine response containing placeholder zeros must not expose them as observations.
        raw.addProperty("connected_seeds", 0); raw.addProperty("connected_peers", 0); raw.addProperty("local_seeding", false);
        unavailable(sample(raw).forDelivery(HASH, 3, engine, 7, false, NOW), "session_inactive");
    }

    @Test public void staleOrMalformedNativeSamplesAreUnknown() {
        JsonObject raw = active(); raw.addProperty("sampled_at", NOW - 15_001);
        unavailable(sample(raw).forDelivery(HASH, 3, engine, 7, false, NOW), "stale_or_invalid_sample");
        raw = active(); raw.addProperty("connected_seeds", -1);
        unavailable(sample(raw).forDelivery(HASH, 3, engine, 7, false, NOW), "stale_or_invalid_sample");
        raw = active(); raw.addProperty("connected_peers", 1.5);
        unavailable(sample(raw).forDelivery(HASH, 3, engine, 7, false, NOW), "stale_or_invalid_sample");
        raw = active(); raw.addProperty("sampled_at", "100000");
        unavailable(sample(raw).forDelivery(HASH, 3, engine, 7, false, NOW), "stale_or_invalid_sample");
    }

    @Test public void snapshotIsIndependentOfLaterJsonMutation() {
        JsonObject raw = active(); SwarmStatusSnapshot sample = sample(raw); raw.addProperty("connected_seeds", 1000);
        JsonObject result = sample.forDelivery(HASH, 3, engine, 7, false, NOW);
        assertEquals(2, result.get("connected_seeds").getAsInt()); result.addProperty("connected_seeds", 1000);
        assertEquals(2, sample.forDelivery(HASH, 3, engine, 7, false, NOW).get("connected_seeds").getAsInt());
    }

    private SwarmStatusSnapshot sample(JsonObject raw) { return new SwarmStatusSnapshot("post", HASH, 3, engine, 7, raw); }
    private static JsonObject active() {
        JsonObject raw = new JsonObject(); raw.addProperty("status_available", true); raw.addProperty("reason", "active");
        raw.addProperty("connected_seeds", 2); raw.addProperty("connected_peers", 5); raw.addProperty("local_seeding", true);
        raw.addProperty("sampled_at", NOW); return raw;
    }
    private static void unavailable(JsonObject result, String reason) {
        assertFalse(result.get("status_available").getAsBoolean()); assertEquals(reason, result.get("reason").getAsString());
        assertFalse(result.has("connected_seeds")); assertFalse(result.has("connected_peers")); assertFalse(result.has("local_seeding"));
    }
}
