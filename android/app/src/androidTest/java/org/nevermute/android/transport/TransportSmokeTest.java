package org.nevermute.android.transport;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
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
            JsonObject torrent = publisher.createTorrent(publication,new File(work,"sample.torrent"));
            String hash=torrent.get("infohash").getAsString();assertEquals(64,hash.length());
            publisher.seed(new File(work,"sample.torrent"),publication.getParentFile());
            assertTrue(publisher.listenPort()>0);
            reader.addDirectPeer("127.0.0.1",publisher.listenPort());
            File received=reader.fetch(hash,new File(work,"received-preview"),Arrays.asList("config/","preview/","README.json"),1024*1024, message -> {});
            assertTrue(new File(received,"config/post.json").isFile());
            assertTrue(new File(received,"preview/text.md").isFile());
            File unwantedIndex = new File(received,"content/index.json");
            assertFalse("Preview request must not fetch the content catalogue; existing bytes="+unwantedIndex.length(),unwantedIndex.exists());
            Protocol.verifyPackage(received,false);
            File full=reader.fetch(hash,new File(work,"received-all"),null,2*1024*1024,message -> {});
            Protocol.verifyPackage(full,true);
        } finally { reader.stop();publisher.stop(); }
    }
}
