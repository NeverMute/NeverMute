package org.nevermute.android.transport;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.frostwire.jlibtorrent.SessionManager;
import com.google.gson.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.nevermute.core.Protocol;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import static org.junit.Assert.*;

/** Exercises the bundled JNI library, v2 hashing, two real sessions and selective download. */
@RunWith(AndroidJUnit4.class)
public class TransportSmokeTest {
    @Test public void nativeV2TorrentAndSelectivePeerTransfer() throws Exception {
        File work = new File(InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir(), "transport-test-" + UUID.randomUUID());
        assertTrue(work.mkdirs());
        File publication = new File(work,"source/sample");
        File attachment = new File(work,"source-payload.bin");
        byte[] payload = new byte[192 * 1024];new Random(71).nextBytes(payload);Files.write(attachment.toPath(),payload);
        JsonObject config = Protocol.defaultNetwork();
        JsonObject identity = Protocol.createIdentity(config,"Transport test","Local smoke fixture","test password");
        Protocol.preparePackage(publication,config,identity,0,"Loopback test","Short","Long","Peer transfer article",new JsonArray(),Collections.singletonList(attachment));
        TorrentEngine publisher = new TorrentEngine(new File(work,"publisher-state"));
        TorrentEngine reader = new TorrentEngine(new File(work,"reader-state"));
        try {
            assertUnavailable(publisher.swarmStatus(Protocol.hex(new byte[32])),"session_inactive");
            assertEquals(0,publisher.sessionEpoch());
            JsonObject torrent = publisher.createTorrent(publication,new File(work,"sample.torrent"));
            String hash=torrent.get("infohash").getAsString();assertEquals(64,hash.length());
            long publisherEpoch=publisher.sessionEpoch();assertTrue(publisherEpoch>0);
            assertUnavailable(publisher.swarmStatus(hash),"torrent_inactive");
            publisher.seed(new File(work,"sample.torrent"),publication.getParentFile());
            JsonObject local=publisher.swarmStatus(hash);
            assertTrue(local.toString(),local.get("status_available").getAsBoolean());
            assertTrue(local.toString(),local.get("local_seeding").getAsBoolean());
            assertEquals(publisherEpoch,local.get("session_epoch").getAsLong());
            assertEquals("Local seeding is separate from the count of connected remote seeds",0,local.get("connected_seeds").getAsInt());
            assertEquals(publisherEpoch,publisher.sessionEpoch());
            java.lang.reflect.Field sessionField=TorrentEngine.class.getDeclaredField("session");sessionField.setAccessible(true);
            SessionManager nativePublisher=(SessionManager)sessionField.get(publisher);
            nativePublisher.pause();
            assertUnavailable(publisher.swarmStatus(hash),"paused");
            nativePublisher.resume();
            assertTrue(publisher.swarmStatus(hash).get("local_seeding").getAsBoolean());
            assertTrue(publisher.listenPort()>0);
            reader.addDirectPeer("127.0.0.1",publisher.listenPort());
            JsonObject[] remoteSeed={null};
            File received=reader.fetch(hash,new File(work,"received-preview"),Arrays.asList("config/","preview/","README.json"),1024*1024, message -> {
                JsonObject sample=reader.swarmStatus(hash);
                if(sample.get("status_available").getAsBoolean()&&sample.get("connected_seeds").getAsInt()>0) remoteSeed[0]=sample;
            });
            assertNotNull("A real download must observe the other session as a connected remote seed",remoteSeed[0]);
            assertTrue(remoteSeed[0].toString(),remoteSeed[0].get("connected_peers").getAsInt()>=remoteSeed[0].get("connected_seeds").getAsInt());
            assertFalse("A preview-only reader does not have the complete torrent",remoteSeed[0].get("local_seeding").getAsBoolean());
            assertTrue(remoteSeed[0].get("sampled_at").getAsLong()>0);
            assertEquals(reader.sessionEpoch(),remoteSeed[0].get("session_epoch").getAsLong());
            assertUnavailable(reader.swarmStatus(hash),"torrent_inactive");
            assertTrue(new File(received,"config/post.json").isFile());
            assertTrue(new File(received,"preview/text.md").isFile());
            File unwantedIndex = new File(received,"content/index.json");
            assertFalse("Preview request must not fetch the content catalogue; existing bytes="+unwantedIndex.length(),unwantedIndex.exists());
            Protocol.verifyPackage(received,false);
            File full=reader.fetch(hash,new File(work,"received-all"),null,2*1024*1024,message -> {});
            Protocol.verifyPackage(full,true);
            long readerEpoch=reader.sessionEpoch();reader.stop();
            assertTrue(reader.sessionEpoch()>readerEpoch);
            assertUnavailable(reader.swarmStatus(hash),"session_inactive");
            long stoppedEpoch=reader.sessionEpoch();reader.stop();
            assertEquals("Polling and stopping an inactive engine cannot restart or replace its session",stoppedEpoch,reader.sessionEpoch());
            assertEquals(stoppedEpoch,reader.swarmStatus(hash).get("session_epoch").getAsLong());
        } finally { reader.stop();publisher.stop(); }
    }

    private static void assertUnavailable(JsonObject sample,String reason) {
        assertFalse(sample.toString(),sample.get("status_available").getAsBoolean());
        assertEquals(reason,sample.get("reason").getAsString());
        assertEquals(0,sample.get("connected_seeds").getAsInt());
        assertEquals(0,sample.get("connected_peers").getAsInt());
        assertFalse(sample.get("local_seeding").getAsBoolean());
    }
}
