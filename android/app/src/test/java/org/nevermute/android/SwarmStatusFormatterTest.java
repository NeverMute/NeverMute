package org.nevermute.android;

import com.google.gson.JsonObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class SwarmStatusFormatterTest {
    private static final long NOW=1800000000000L;

    @Test public void connectedSeedersAndLocalCopyAreAnObservedLowerBound(){
        SwarmStatusFormatter.Presentation status=SwarmStatusFormatter.format(sample(2,true,NOW),NOW);
        assertTrue(status.available);assertEquals("Known seeders: 3+",status.summary);
        assertEquals("2 connected · You are seeding",status.detail);
        assertTrue(status.text().contains("network total unknown"));
    }
    @Test public void activeZeroIsDifferentFromUnmeasured(){
        SwarmStatusFormatter.Presentation active=SwarmStatusFormatter.format(sample(0,false,NOW),NOW);
        assertEquals("Known seeders: 0+",active.summary);assertTrue(active.available);
        JsonObject inactive=new JsonObject();inactive.addProperty("status_available",false);
        inactive.addProperty("connected_seeds",0);inactive.addProperty("local_seeding",false);
        SwarmStatusFormatter.Presentation unknown=SwarmStatusFormatter.format(inactive,NOW);
        assertFalse(unknown.available);assertEquals(SwarmStatusFormatter.UNKNOWN,unknown.summary);
        assertFalse(unknown.text().contains("0 connected"));
    }
    @Test public void unavailableAndPausedSnapshotsNeverInventCounts(){
        assertEquals(SwarmStatusFormatter.UNKNOWN,SwarmStatusFormatter.format(null,NOW).summary);
        JsonObject paused=new JsonObject();paused.addProperty("status_available",false);paused.addProperty("reason","paused");
        assertEquals("Transfers are paused.",SwarmStatusFormatter.format(paused,NOW).detail);
    }
    @Test public void staleMissingAndInvalidObservationsBecomeUnknown(){
        assertFalse(SwarmStatusFormatter.format(sample(9,true,NOW-15001),NOW).available);
        assertFalse(SwarmStatusFormatter.format(sample(-1,true,NOW),NOW).available);
        JsonObject missing=sample(4,true,NOW);missing.remove("local_seeding");
        assertFalse(SwarmStatusFormatter.format(missing,NOW).available);
        JsonObject fractional=sample(4,true,NOW);fractional.addProperty("connected_seeds",2.5);
        assertFalse(SwarmStatusFormatter.format(fractional,NOW).available);
        assertFalse(SwarmStatusFormatter.format(sample(4,true,NOW+1001),NOW).available);
    }
    private static JsonObject sample(long connected,boolean local,long when){JsonObject sample=new JsonObject();sample.addProperty("status_available",true);sample.addProperty("connected_seeds",connected);sample.addProperty("local_seeding",local);sample.addProperty("sampled_at",when);return sample;}
}
