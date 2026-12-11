package org.nevermute.tools;

import com.google.gson.JsonObject;
import org.nevermute.core.Protocol;
import org.nevermute.android.transport.DhtClient;
import java.security.SecureRandom;
import java.util.concurrent.*;

/** Optional public-UDP probe. Outputs only public identifiers and a bounded result receipt. */
public final class LiveDhtProbe {
    public static void main(String[] args) throws Exception {
        byte[] randomTarget = new byte[20]; new SecureRandom().nextBytes(randomTarget);
        final String target = args.length == 1 ? args[0] : Protocol.hex(randomTarget);
        if (!target.matches("[0-9a-f]{40}")) throw new IllegalArgumentException("Argument must be a lowercase-hex 20-byte DHT target");
        DhtClient reader = new DhtClient();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        long started = System.currentTimeMillis();
        JsonObject receipt = new JsonObject();
        receipt.addProperty("probe", "public-bep44-lookup-only");
        receipt.addProperty("search_key", target); receipt.addProperty("random_target", args.length == 0);
        receipt.addProperty("put_attempted", false);
        receipt.addProperty("content_fetch_tested", false);
        Future<JsonObject> task = executor.submit(() -> {
            JsonObject found = reader.lookup(target);
            receipt.addProperty("reachable_dht", true);
            receipt.addProperty("verified_record_found", found != null);
            receipt.addProperty("status", found == null ? "dht-reachable-no-record-at-target" : "signed-record-verified");
            return receipt;
        });
        try { task.get(60, TimeUnit.SECONDS); }
        catch (TimeoutException ex) { receipt.addProperty("status", "probe-timeout"); task.cancel(true); }
        catch (ExecutionException ex) {
            Throwable cause = ex.getCause(); receipt.addProperty("status", "connectivity-not-verified");
            receipt.addProperty("error", cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage()));
        } finally {
            reader.cancel(); executor.shutdownNow();
            receipt.addProperty("elapsed_ms", System.currentTimeMillis() - started);
        }
        System.out.println(Protocol.canonical(receipt));
    }
}
