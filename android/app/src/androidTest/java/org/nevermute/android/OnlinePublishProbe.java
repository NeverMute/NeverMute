package org.nevermute.android;

import android.content.Context;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.gson.JsonObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.nevermute.core.Protocol;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Explicitly enabled emulator-only public-network probe; skipped by normal test runs. */
@RunWith(AndroidJUnit4.class)
public final class OnlinePublishProbe {
    @Test public void publishActualSignedRootThroughController() throws Exception {
        Assume.assumeTrue("Pass liveNetwork=true to enable a public-network publication", "true".equals(InstrumentationRegistry.getArguments().getString("liveNetwork")));
        Assume.assumeTrue("This probe must not modify a physical phone", Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish") || Build.MODEL.startsWith("sdk") || Build.FINGERPRINT.contains("generic"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        if (Build.VERSION.SDK_INT >= 33) {
            try (ParcelFileDescriptor ignored = InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .executeShellCommand("pm grant " + context.getPackageName() + " android.permission.POST_NOTIFICATIONS")) { }
        }
        ClientRepository repo = ClientRepository.open(context);
        JsonObject receipt = new JsonObject(); receipt.addProperty("probe", "actual-android-controller-publication");
        receipt.addProperty("personal_content", false); receipt.addProperty("status", "started");
        long started = System.currentTimeMillis(); NetworkController controller = new NetworkController(context, repo);
        AtomicReference<JsonObject> postRef = new AtomicReference<>(); AtomicReference<Exception> failure = new AtomicReference<>();
        boolean completed = false;
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            String network = repo.addNetwork(Protocol.defaultNetwork());
            JsonObject channel = repo.createChannel(network, "Network probe", "Generated public fixture for NeverMute connectivity verification; contains no personal content.", "ephemeral-probe-" + System.nanoTime());
            JsonObject post = repo.channelPosts(ClientRepository.text(channel, "id")).get(0); postRef.set(post);
            CountDownLatch outcome = new CountDownLatch(1);
            controller.publish(post, progress -> {
                JsonObject current = repo.post(ClientRepository.text(post, "id"));
                if (ClientRepository.bool(current, "dht_announced")) outcome.countDown();
            }, error -> { failure.set(error); outcome.countDown(); });
            completed = outcome.await(120, TimeUnit.SECONDS);
        } catch (Exception ex) { failure.set(ex); }
        finally {
            JsonObject post = postRef.get();
            JsonObject current = post == null ? null : repo.post(ClientRepository.text(post, "id"));
            if (current != null) for (String key : new String[]{"network_id", "author_id", "search_key", "infohash", "index"})
                if (current.has(key)) receipt.add(key, current.get(key));
            boolean announced = ClientRepository.bool(current, "dht_announced");
            receipt.addProperty("dht_announced", announced);
            receipt.addProperty("status", announced ? "dht-pointer-published" : failure.get() != null ? "publication-failed" : "publication-timeout");
            if (failure.get() != null) receipt.addProperty("error", failure.get().getClass().getSimpleName() + ": " + failure.get().getMessage());
            receipt.addProperty("elapsed_ms", System.currentTimeMillis() - started);
            String publicReceipt = Protocol.canonical(receipt);
            android.util.Log.i("NeverMuteOnlineProbe", publicReceipt);
            ClientRepository.writeAtomic(new File(context.getCacheDir(), "live-publish-receipt.json"), publicReceipt);
            controller.pauseAll();
        }
        assertTrue("No public DHT acknowledgement was confirmed; see live-publish-receipt.json", receipt.get("dht_announced").getAsBoolean());
    }
}
