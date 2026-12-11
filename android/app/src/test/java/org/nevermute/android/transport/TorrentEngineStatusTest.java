package org.nevermute.android.transport;

import com.google.gson.JsonObject;
import java.io.File;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

/** These guarantees must hold even in a JVM with no native library or Android runtime. */
public class TorrentEngineStatusTest {
    @Test public void inactiveStatusDoesNotStartNativeSessionOrCreateStorage() {
        File state=new File(System.getProperty("java.io.tmpdir"),"nevermute-status-"+UUID.randomUUID());
        TorrentEngine engine=new TorrentEngine(state);
        for(int i=0;i<3;i++) {
            JsonObject sample=engine.swarmStatus("a".repeat(64));
            assertUnavailable(sample,"session_inactive");
            assertEquals(0,sample.get("session_epoch").getAsLong());
            assertTrue(sample.get("sampled_at").getAsLong()>0);
        }
        engine.stop();
        assertEquals(0,engine.sessionEpoch());
        assertFalse(state.exists());
    }

    @Test public void invalidHashNeverTouchesNativeSession() {
        File state=new File(System.getProperty("java.io.tmpdir"),"nevermute-status-"+UUID.randomUUID());
        TorrentEngine engine=new TorrentEngine(state);
        for(String hash:new String[]{null,"","a".repeat(40),"z".repeat(64),"a".repeat(65)})
            assertUnavailable(engine.swarmStatus(hash),"invalid_infohash");
        assertEquals(0,engine.sessionEpoch());
        assertFalse(state.exists());
    }

    private static void assertUnavailable(JsonObject sample,String reason) {
        assertFalse(sample.get("status_available").getAsBoolean());
        assertEquals(reason,sample.get("reason").getAsString());
        assertEquals(0,sample.get("connected_seeds").getAsInt());
        assertEquals(0,sample.get("connected_peers").getAsInt());
        assertFalse(sample.get("local_seeding").getAsBoolean());
    }
}
