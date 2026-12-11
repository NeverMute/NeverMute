package org.nevermute.android.transport;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.frostwire.jlibtorrent.Address;
import com.frostwire.jlibtorrent.SessionManager;
import com.frostwire.jlibtorrent.swig.ip_filter;
import com.google.gson.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.nevermute.core.Protocol;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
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
        StringBuilder article=new StringBuilder("# Peer transfer article\n\n");
        while(article.length()<32*1024)article.append("Bounded preview content for a real native peer transfer.\n");
        Protocol.preparePackage(publication,config,identity,0,"Loopback test","Short","Long",article.toString(),new JsonArray(),Collections.singletonList(attachment));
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
            reader.start();
            SessionManager nativeReader=(SessionManager)sessionField.get(reader);
            ip_filter originalClasses=nativeReader.swig().get_peer_class_filter();
            ip_filter limitedClasses=new ip_filter();
            Address loopback=new Address("127.0.0.1");
            // Local peers otherwise bypass the global bandwidth limit in libtorrent.
            // Class 0 is the built-in global class; this IP filter uses class bitmasks.
            // Cover LSD-discovered LAN/IPv6 peers as well as the explicit loopback hint.
            limitedClasses.add_rule(new Address("0.0.0.0").swig(),new Address("255.255.255.255").swig(),1L);
            limitedClasses.add_rule(new Address("::").swig(),new Address("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff").swig(),1L);
            assertEquals(1L,limitedClasses.access(loopback.swig()));
            nativeReader.swig().set_peer_class_filter(limitedClasses);
            assertEquals(1L,nativeReader.swig().get_peer_class_filter().access(loopback.swig()));
            nativeReader.downloadRateLimit(2048);
            AtomicReference<JsonObject> remoteSeed=new AtomicReference<>(),lastSample=new AtomicReference<>();
            Runnable sampleSwarm=()->{
                JsonObject sample=reader.swarmStatus(hash);
                lastSample.set(sample);
                if(sample.get("status_available").getAsBoolean()&&sample.get("connected_seeds").getAsInt()>0)remoteSeed.set(sample);
            };
            ScheduledExecutorService sampler=Executors.newSingleThreadScheduledExecutor();
            sampler.scheduleAtFixedRate(sampleSwarm,0,50,TimeUnit.MILLISECONDS);
            File received;
            try {
                // Progress callbacks alone can miss a complete loopback transfer between polls.
                // A bounded preview and test-only bandwidth cap leave a real observation window.
                received=reader.fetch(hash,new File(work,"received-preview"),Arrays.asList("config/","preview/","README.json"),1024*1024,message->sampleSwarm.run());
            } finally {
                sampler.shutdownNow();sampler.awaitTermination(2,TimeUnit.SECONDS);
                nativeReader.downloadRateLimit(0);
                nativeReader.swig().set_peer_class_filter(originalClasses);
            }
            JsonObject observed=remoteSeed.get();
            assertNotNull("A real download must observe the other session as a connected remote seed; last="+lastSample.get(),observed);
            assertTrue(observed.toString(),observed.get("connected_peers").getAsInt()>=observed.get("connected_seeds").getAsInt());
            assertFalse("A preview-only reader does not have the complete torrent",observed.get("local_seeding").getAsBoolean());
            assertTrue(observed.get("sampled_at").getAsLong()>0);
            assertEquals(reader.sessionEpoch(),observed.get("session_epoch").getAsLong());
            android.util.Log.i("NeverMuteTransportTest","Observed real remote seed: "+observed);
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
