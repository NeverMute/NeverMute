package org.nevermute.android;

import android.os.Build;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.gson.JsonObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.nevermute.core.Protocol;
import java.util.Collections;
import static org.junit.Assert.*;

/** Emulator-only regressions for normal authoring errors; no publication or network access. */
@RunWith(AndroidJUnit4.class)
public final class RepositoryRegressionTest {
    private ClientRepository repo;
    @Before public void emulatorOnly() throws Exception {
        Assume.assumeTrue("Never create test channels on a physical phone", Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish") || Build.MODEL.startsWith("sdk") || Build.FINGERPRINT.contains("generic"));
        repo=ClientRepository.open(InstrumentationRegistry.getInstrumentation().getTargetContext());
    }
    @Test public void correctedPostCanBePreparedAfterValidationFailure() throws Exception {
        String network=repo.addNetwork(Protocol.defaultNetwork());
        JsonObject channel=repo.createChannel(network,"Retry regression","A local test channel.","test-password-"+System.nanoTime());
        String id=ClientRepository.text(channel,"id");
        try {
            repo.preparePost(id,new String(new char[161]).replace('\0','X'),"Short","Long","Body",0,Collections.emptyList(),Collections.emptyMap());
            fail("An overlong title must be rejected");
        } catch(IllegalArgumentException expected) { }
        assertEquals(0,ClientRepository.number(channel,"last_index",-1));
        JsonObject post=repo.preparePost(id,"Corrected title","Short","Long","Body",0,Collections.emptyList(),Collections.emptyMap());
        assertEquals("1",ClientRepository.text(post,"index"));Protocol.verifyPackage(repo.packageDir(post),true);
    }
    @Test public void rootPreviewIsBoundedWithoutTruncatingChannelInformation() throws Exception {
        String network=repo.addNetwork(Protocol.defaultNetwork());
        String name=new String(new char[200]).replace('\0','N'),bio=new String(new char[1200]).replace('\0','D');
        JsonObject channel=repo.createChannel(network,name,bio,"test-password-"+System.nanoTime());
        JsonObject root=repo.channelPosts(ClientRepository.text(channel,"id")).get(0);
        JsonObject verified=Protocol.verifyPackage(repo.packageDir(root),true);
        assertEquals(name,verified.getAsJsonObject("channel_config").get("name").getAsString());
        assertEquals(bio,verified.getAsJsonObject("channel_config").get("description").getAsString());
        assertEquals(160,verified.get("title").getAsString().length());
        assertEquals(800,verified.get("long_preview").getAsString().length());
    }
}
