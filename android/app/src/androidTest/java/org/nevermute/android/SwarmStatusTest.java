package org.nevermute.android;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import com.google.gson.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.nevermute.core.PostLinks;
import org.nevermute.core.Protocol;
import java.io.InputStream;
import static org.junit.Assert.*;

/** Read-only swarm viewing must not publish, download, or mistake an unknown count for zero. */
@RunWith(AndroidJUnit4.class)
public class SwarmStatusTest {
    private static ClientRepository repository;
    private static UiDevice device;

    @BeforeClass public static void emulatorOnly() throws Exception {
        Assume.assumeTrue("This UI fixture must not modify a physical phone",Build.HARDWARE.contains("ranchu")||Build.HARDWARE.contains("goldfish")||Build.MODEL.startsWith("sdk")||Build.FINGERPRINT.contains("generic"));
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();repository=ClientRepository.open(context);
        device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        if(Build.VERSION.SDK_INT>=33){try(InputStream result=new ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand("pm grant "+context.getPackageName()+" android.permission.POST_NOTIFICATIONS"))){byte[] buffer=new byte[256];while(result.read(buffer)!=-1){}}}
    }

    @Test public void unpublishedPreviewRemainsUnmeasuredWithoutStartingTransfers() throws Exception {
        JsonObject post=unpublishedCachedPost();
        if(post==null){repository.createLocalSample();post=unpublishedCachedPost();}
        assertNotNull("A signed local sample must be available",post);int jobsBefore=repository.jobs().size();
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        Intent incoming=new Intent(context,MainActivity.class).setAction(Intent.ACTION_VIEW).setData(Uri.parse(PostLinks.neverMute(post)));
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(incoming)){
            assertUnmeasured();
            SystemClock.sleep(5500); // Include a live sampling interval, not only the initial placeholder.
            assertUnmeasured();assertEquals("Viewing seeder status must not queue a transfer",jobsBefore,repository.jobs().size());
            scenario.recreate();assertUnmeasured();
            assertEquals("Recreation must not start a torrent to count peers",jobsBefore,repository.jobs().size());
        }
    }

    private static void assertUnmeasured(){UiObject2 status=device.wait(Until.findObject(By.desc("Seeder status")),15000);assertNotNull("Preview must expose seeder status",status);String label=status.getText();assertTrue(label.startsWith(SwarmStatusFormatter.UNKNOWN));assertFalse("Unknown must not be shown as an observed zero",label.contains("0 connected"));assertTrue(label.contains("network total unknown"));}
    private static JsonObject unpublishedCachedPost(){for(JsonElement entry:repository.posts()){JsonObject post=entry.getAsJsonObject();if(!ClientRepository.text(post,"infohash").isEmpty())continue;try{Protocol.verifyPackage(repository.packageDir(post),false);return post.deepCopy();}catch(Exception ignored){}}return null;}
}
