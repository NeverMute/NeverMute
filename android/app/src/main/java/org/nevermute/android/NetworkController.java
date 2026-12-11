package org.nevermute.android;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import com.google.gson.*;
import org.nevermute.android.transport.DhtClient;
import org.nevermute.android.transport.TorrentEngine;
import org.nevermute.core.Protocol;
import org.nevermute.core.PostLinks;
import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import static org.nevermute.android.ClientRepository.*;

/** Serial, verified publication/discovery/download operations shared by phone and DeX. */
public final class NetworkController {
    private static final Object ENGINE_LOCK = new Object();
    private static volatile TorrentEngine sharedEngine;
    private static final AtomicBoolean PAUSED = new AtomicBoolean(false);
    private static final AtomicBoolean PAUSING = new AtomicBoolean(false);
    private static final AtomicBoolean RESUME_WAITING = new AtomicBoolean(false);
    private static final AtomicBoolean RESTORED_QUEUE = new AtomicBoolean(false);
    private static final AtomicLong EPOCH = new AtomicLong();
    private static final Set<String> ACTIVE = ConcurrentHashMap.newKeySet();
    private static final Set<String> SEEDING = ConcurrentHashMap.newKeySet();
    private static final Set<DhtClient> ACTIVE_DHT = ConcurrentHashMap.newKeySet();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService SWARM_SAMPLER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "NeverMute-swarm-status"); thread.setDaemon(true); return thread;
    });
    private static final List<String> PREVIEW_PATHS = Arrays.asList("config/", "preview/", "README.json");
    private static final int DISCOVERY_LIMIT = 12;
    private final Context context;
    private final ClientRepository repo;
    private final CacheManager cache;

    public NetworkController(Context context, ClientRepository repo) {
        this.context = context.getApplicationContext(); this.repo = repo; this.cache = new CacheManager(repo);
        if (RESTORED_QUEUE.compareAndSet(false, true)) {
            synchronized (repo) {
                boolean interrupted = false;
                for (JsonElement element : repo.jobs()) {
                    JsonObject job = element.getAsJsonObject();
                    if (Arrays.asList("Queued", "Running", "Seeding", "Published").contains(text(job, "status"))) {
                        job.addProperty("status", "Paused"); job.addProperty("detail", "The app restarted; choose Resume to retry this operation."); interrupted = true;
                    }
                }
                if (interrupted) { PAUSED.set(true); try { repo.save(); } catch (Exception ignored) {} }
            }
            repo.worker.execute(() -> {
                try {
                    for (JsonElement element : repo.channels()) {
                        JsonObject channel = element.getAsJsonObject();
                        String protectedId = "none".equals(value(channel, "cache_mode", "latest")) ? "" : selectedPost();
                        cache.enforce(text(channel, "id"), protectedId);
                        if (!bool(channel, "owned") && "none".equals(value(channel, "cache_mode", "latest"))) {
                            synchronized (repo) {
                                for (JsonObject post : repo.channelPosts(text(channel, "id"))) if (!bool(post, "owned") && !bool(post, "sample")) {
                                    for (String field : Arrays.asList("markdown", "text", "short_preview", "long_preview")) post.remove(field);
                                    post.addProperty("title", "Post #" + text(post, "index"));
                                }
                            }
                        }
                    }
                    File[] stale = repo.inboxDir.listFiles();
                    if (stale != null) for (File file : stale)
                        if (file.getName().startsWith("transfer-") && file.getCanonicalPath().startsWith(repo.inboxDir.getCanonicalPath() + File.separator)) CacheManager.removeTree(file);
                    repo.save();
                } catch (Exception ignored) { }
            });
        }
    }

    public void publish(JsonObject post, Consumer<String> progress, Consumer<Exception> error) {
        JsonObject args = new JsonObject(); args.addProperty("post_id", text(post, "id"));
        enqueue("publish", text(post, "id"), args, "Publish " + value(post, "title", "post"), progress, error,
                job -> publishNow(requiredPost(text(post, "id")), job));
    }

    public void addByLink(String link, Consumer<JsonObject> success, Consumer<Exception> error) {
        String trimmed = link == null ? "" : link.trim();
        JsonObject args = new JsonObject(); args.addProperty("link", trimmed);
        String target = Protocol.sha256(trimmed.getBytes(StandardCharsets.UTF_8));
        enqueue("add", target, args, "Add channel", null, error, job -> {
            Link parsed = parseLink(trimmed); JsonObject record = null;
            if (parsed.infohash == null) {
                job.progress("Resolving the signed DHT pointer");
                record = lookup(parsed.target, parsed.network, parsed.author, job);
                if (record == null) throw new IOException("No pointer was found at this time. Retry when the author or a replica is online.");
                parsed.infohash = text(record.getAsJsonObject("v"), "infohash");
            }
            JsonObject channel = channelOrDefaults(parsed.network, parsed.author);
            JsonObject incoming = fetchAndImport(parsed.infohash, channel, record, null, parsed.target, PREVIEW_PATHS, false, job);
            job.done("Channel added; the verified preview is available");
            deliver(success, incoming);
        });
    }

    public void refreshChannel(String channelId, Consumer<String> progress, Consumer<Exception> error) {
        JsonObject args = new JsonObject(); args.addProperty("channel_id", channelId);
        enqueue("refresh", channelId, args, "Refresh channel", progress, error, job -> refreshNow(channelId, job));
    }

    public void downloadPost(String postId, boolean includeContent, Consumer<String> progress, Consumer<Exception> error) {
        JsonObject args = new JsonObject(); args.addProperty("post_id", postId); args.addProperty("include_content", includeContent);
        enqueue(includeContent ? "download-all" : "preview", postId, args, includeContent ? "Download post content" : "Load post preview", progress, error,
                job -> {
                    JsonObject post = requiredPost(postId);
                    if (includeContent) {
                        try {
                            Protocol.verifyPackage(repo.packageDir(post), true);
                            post.addProperty("status", "Publication verified"); repo.registerPost(post);
                            job.done("The complete publication is already present and verified"); return;
                        } catch (Exception ignored) { /* A partial package may be completed by the transfer below. */ }
                    }
                    JsonObject incoming = fetchKnown(post, includeContent ? null : PREVIEW_PATHS, includeContent, job);
                    cache.enforce(text(incoming, "channel_id"), text(incoming, "id"));
                    job.done(includeContent ? "All publication files downloaded and verified" : "Preview downloaded and verified");
                });
    }

    public void fetchContentIndex(String postId, Consumer<String> progress, Consumer<Exception> error) {
        JsonObject args = new JsonObject(); args.addProperty("post_id", postId);
        enqueue("catalogue", postId, args, "Load content catalogue", progress, error,
                job -> { catalogueNow(requiredPost(postId), job); job.done("Content catalogue downloaded and authenticated"); });
    }

    public void downloadFile(String postId, String path, Consumer<String> progress, Consumer<Exception> error) {
        JsonObject args = new JsonObject(); args.addProperty("post_id", postId); args.addProperty("path", path);
        enqueue("file", postId + ":" + path, args, "Download file", progress, error, job -> {
            Protocol.validatePath(path);
            if (!path.startsWith("content/") || "content/index.json".equals(path)) throw new IOException("Select a payload file from the verified catalogue.");
            JsonObject post = requiredPost(postId); JsonObject catalogue = catalogueNow(post, job);
            JsonObject entry = null;
            for (JsonElement element : catalogue.getAsJsonArray("files"))
                if (path.equals(text(element.getAsJsonObject(), "path"))) entry = element.getAsJsonObject();
            if (entry == null) throw new IOException("This file is not declared by the signed content catalogue.");
            File local = safeFile(repo.packageDir(post), path);
            if (matches(local, entry)) { job.done("The selected file is already present and verified"); return; }
            List<String> wanted = new ArrayList<>(PREVIEW_PATHS); wanted.add("content/index.json"); wanted.add(path);
            JsonObject incoming = fetchKnown(post, wanted, false, job);
            JsonObject verifiedCatalogue = Protocol.verifyContentIndex(repo.packageDir(incoming), incoming.getAsJsonObject("content_index"));
            JsonObject verifiedEntry = null;
            for (JsonElement element : verifiedCatalogue.getAsJsonArray("files"))
                if (path.equals(text(element.getAsJsonObject(), "path"))) verifiedEntry = element.getAsJsonObject();
            if (verifiedEntry == null || !matches(safeFile(repo.packageDir(incoming), path), verifiedEntry)) throw new IOException("Downloaded file does not match the authenticated catalogue.");
            incoming.addProperty("status", "Selected file verified"); repo.registerPost(incoming);
            job.done("Selected file downloaded and verified");
        });
    }

    public void pauseAll() { pauseAllGlobal(context, "Paused by the user"); }

    /** Samples only an existing torrent handle, independently of the transfer queue. Never starts networking. */
    public void swarmStatus(String postId, Consumer<JsonObject> callback) {
        if (callback == null) return;
        long requestedEpoch = EPOCH.get();
        SWARM_SAMPLER.execute(() -> {
            String hash = postInfohash(postId); TorrentEngine observedEngine = sharedEngine;
            JsonObject raw; long observedSession = observedEngine == null ? 0 : observedEngine.sessionEpoch();
            if (PAUSED.get() || PAUSING.get()) raw = SwarmStatusSnapshot.unavailable(postId, hash, "paused", System.currentTimeMillis());
            else if (hash == null) raw = SwarmStatusSnapshot.unavailable(postId, "", "post_missing", System.currentTimeMillis());
            else if (!hash.matches("[0-9a-f]{64}")) raw = SwarmStatusSnapshot.unavailable(postId, hash, "infohash_unavailable", System.currentTimeMillis());
            else if (observedEngine == null) raw = SwarmStatusSnapshot.unavailable(postId, hash, "session_inactive", System.currentTimeMillis());
            else {
                try {
                    raw = observedEngine.swarmStatus(hash);
                    observedSession = SwarmStatusSnapshot.number(raw, "session_epoch");
                } catch (RuntimeException | LinkageError ex) {
                    raw = SwarmStatusSnapshot.unavailable(postId, hash, "native_status_error", System.currentTimeMillis());
                }
            }
            SwarmStatusSnapshot snapshot = new SwarmStatusSnapshot(postId, hash == null ? "" : hash,
                    requestedEpoch, observedEngine, observedSession, raw);
            MAIN.post(() -> {
                TorrentEngine current = sharedEngine;
                callback.accept(snapshot.forDelivery(postInfohash(postId), EPOCH.get(), current,
                        current == null ? 0 : current.sessionEpoch(), PAUSED.get() || PAUSING.get(), System.currentTimeMillis()));
            });
        });
    }

    private String postInfohash(String postId) {
        synchronized (repo) { JsonObject post = repo.post(postId); return post == null ? null : text(post, "infohash").toLowerCase(Locale.ROOT); }
    }

    static void serviceStopped(Context context) {
        if (!PAUSED.get() && (!ACTIVE.isEmpty() || !SEEDING.isEmpty()))
            pauseAllGlobal(context, "The foreground transfer service stopped; resume from Downloads when ready.");
    }

    public void resumeAll() {
        if (PAUSING.get()) {
            if (RESUME_WAITING.compareAndSet(false, true)) new Thread(() -> {
                try { while (PAUSING.get()) Thread.sleep(50); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
                finally { RESUME_WAITING.set(false); }
                MAIN.post(this::resumeAll);
            }, "NeverMute-resume").start();
            return;
        }
        PAUSED.set(false);
        List<JsonObject> jobs = new ArrayList<>();
        synchronized (repo) { for (JsonElement e : repo.jobs()) if ("Paused".equals(text(e.getAsJsonObject(), "status"))) jobs.add(e.getAsJsonObject().deepCopy()); }
        for (JsonObject job : jobs) {
            JsonObject args = job.has("arguments") ? job.getAsJsonObject("arguments") : new JsonObject();
            switch (text(job, "operation")) {
                case "publish": if (repo.post(text(args, "post_id")) != null) publish(repo.post(text(args, "post_id")), null, null); break;
                case "add": addByLink(text(args, "link"), null, null); break;
                case "refresh": refreshChannel(text(args, "channel_id"), null, null); break;
                case "download-all": downloadPost(text(args, "post_id"), true, null, null); break;
                case "preview": downloadPost(text(args, "post_id"), false, null, null); break;
                case "catalogue": fetchContentIndex(text(args, "post_id"), null, null); break;
                case "file": downloadFile(text(args, "post_id"), text(args, "path"), null, null); break;
            }
        }
    }

    static void pauseAllGlobal(Context context, String reason) {
        PAUSED.set(true); EPOCH.incrementAndGet(); SEEDING.clear();
        for (DhtClient client : ACTIVE_DHT) client.cancel();
        if (!PAUSING.compareAndSet(false, true)) return;
        new Thread(() -> {
            synchronized (ENGINE_LOCK) {
                if (sharedEngine != null) { try { sharedEngine.stop(); } catch (Exception ignored) {} sharedEngine = null; }
            }
            try {
                ClientRepository repo = ClientRepository.open(context);
                synchronized (repo) {
                    for (JsonElement element : repo.jobs()) {
                        JsonObject job = element.getAsJsonObject(); String status = text(job, "status");
                        if (ACTIVE.contains(text(job, "id")) || Arrays.asList("Queued", "Running", "Seeding", "Published").contains(status)) {
                            job.addProperty("status", "Paused"); job.addProperty("detail", reason); job.addProperty("updated", System.currentTimeMillis());
                        }
                    }
                    for (JsonElement element : repo.posts()) {
                        JsonObject post = element.getAsJsonObject();
                        if (bool(post, "owned") && text(post, "status").contains("Seeding"))
                            post.addProperty("status", bool(post, "dht_announced") ? "DHT pointer published; seeding paused" : "Seeding paused; pointer pending");
                    }
                    repo.save();
                }
            } catch (Exception ignored) { }
            TransferService.finish(context); PAUSING.set(false);
        }, "NeverMute-pause").start();
    }

    private void publishNow(JsonObject post, Job job) throws Exception {
        JsonObject channel = requiredChannel(text(post, "channel_id"));
        if (!bool(channel, "owned")) throw new IOException("Only the owner of this channel can publish.");
        JsonObject identity = repo.identity(channel); File packageDir = repo.packageDir(post);
        job.progress("Verifying the fixed signed package"); JsonObject verified = Protocol.verifyPackage(packageDir, true);
        assertSamePost(post, verified);
        File torrents = new File(repo.rootDir, "torrents"); torrents.mkdirs();
        File torrentFile = new File(torrents, text(post, "id") + ".torrent");
        TorrentEngine engine = engine(); job.check();
        JsonObject torrent = engine.createTorrent(packageDir, torrentFile);
        String infohash = text(torrent, "infohash"); requireHex(infohash, 64, "v2 infohash");
        if (post.has("infohash") && !text(post, "infohash").isEmpty() && !infohash.equals(text(post, "infohash")))
            throw new IOException("Torrent identity changed for a fixed signed publication. The existing announcement was preserved.");
        post.addProperty("infohash", infohash); post.addProperty("torrent_path", torrentFile.getAbsolutePath());
        if (torrent.has("magnet")) post.add("magnet", torrent.get("magnet"));
        post.addProperty("status", "Torrent prepared locally"); repo.registerPost(post);
        job.progress("Starting the torrent seed"); job.check(); engine.seed(torrentFile, packageDir.getParentFile());
        SEEDING.add(text(post, "id")); post.addProperty("status", "Seeding; DHT pointer pending"); repo.registerPost(post);
        job.progress("Publishing the signed DHT pointer"); job.check();
        JsonObject record = Protocol.signLookup(identity, verified, infohash);
        DhtClient publisher = new DhtClient(); int accepted;
        ACTIVE_DHT.add(publisher);
        try { accepted = publisher.put(record); } finally { ACTIVE_DHT.remove(publisher); }
        job.check();
        if (accepted <= 0) throw new IOException("The torrent is seeding, but no DHT node accepted its pointer. Retry publication.");
        post.addProperty("dht_announced", true); post.addProperty("status", "Seeding · DHT pointer published");
        post.add("lookup_record", record); repo.registerPost(post);
        job.finish("Published", "Seeding; pointer accepted by " + accepted + " DHT nodes");
    }

    private void refreshNow(String channelId, Job job) throws Exception {
        JsonObject channel = requiredChannel(channelId); String network = text(channel, "network_id"), author = text(channel, "author_id");
        boolean noCache = "none".equals(value(channel, "cache_mode", "latest"));
        ArrayDeque<Candidate> candidates = new ArrayDeque<>(); Set<String> seen = new HashSet<>();
        List<JsonObject> known = repo.channelPosts(channelId);
        for (JsonObject post : known) if (post.has("next_search_key")) addCandidate(candidates, text(post, "next_search_key"), nextIndex(text(post, "index")));
        if (channel.has("root_search_key")) addCandidate(candidates, text(channel, "root_search_key"), "0");
        for (JsonObject post : known) {
            try { addHistoryCandidates(candidates, Protocol.verifyPackage(repo.packageDir(post), false)); } catch (Exception ignored) { }
        }
        int probes = 0, found = 0, unavailable = 0; long deadline = System.currentTimeMillis() + 120000;
        while (!candidates.isEmpty() && probes < DISCOVERY_LIMIT && System.currentTimeMillis() < deadline) {
            job.check(); Candidate candidate = candidates.removeFirst(); if (!seen.add(candidate.key)) continue;
            String id = channelId + "." + candidate.key; JsonObject existing = repo.post(id);
            if (existing != null) {
                if (noCache || new File(repo.packageDir(existing), "config/post.json").isFile()) continue;
                List<JsonObject> currentPosts=repo.channelPosts(channelId);int rank=-1;
                for(int i=0;i<currentPosts.size();i++)if(id.equals(text(currentPosts.get(i),"id"))){rank=i;break;}
                if(rank>=0&&!CacheRules.keep(value(channel,"cache_mode","latest"),rank,(int)number(channel,"cache_n",24),number(existing,"cached_at",0),(int)number(channel,"cache_days",30),System.currentTimeMillis()))continue;
            }
            probes++; job.progress("Looking up post " + candidate.index + " (" + probes + "/" + DISCOVERY_LIMIT + ")");
            JsonObject record = lookup(candidate.key, network, author, job);
            if (record == null) { unavailable++; continue; }
            JsonObject value = record.getAsJsonObject("v");
            if (!candidate.index.isEmpty() && !candidate.index.equals(text(value, "post_index"))) throw new IOException("A signed history link resolves to a different post index.");
            JsonObject incoming;
            if (noCache) {
                incoming = knownPost(record); JsonObject old = repo.post(text(incoming, "id"));
                if (old == null) repo.registerPost(incoming); found++; continue;
            }
            incoming = fetchAndImport(text(value, "infohash"), channel, record, candidate.index, candidate.key, PREVIEW_PATHS, false, job);
            found++; addCandidate(candidates, text(incoming, "next_search_key"), nextIndex(text(incoming, "index")));
            try { addHistoryCandidates(candidates, Protocol.verifyPackage(repo.packageDir(incoming), false)); } catch (Exception ignored) { }
            if (bool(channel, "cache_content") && autoConnectionAllowed(channel)) {
                try { incoming = fetchKnown(incoming, null, true, job); }
                catch (Exception ex) { job.check(); job.progress("Preview retained; automatic content skipped: " + safeMessage(ex)); }
            }
            cache.enforce(channelId, selectedPost());
        }
        cache.enforce(channelId, selectedPost());
        String detail = found + " verified post" + (found == 1 ? "" : "s") + " found";
        if (unavailable > 0) detail += "; " + unavailable + " pointers unavailable at this time";
        if (!candidates.isEmpty()) detail += "; discovery is bounded — refresh again to continue";
        else detail += "; this does not establish a complete history";
        channel.addProperty("discovery_status", detail); channel.addProperty("last_refresh", System.currentTimeMillis()); repo.save();
        job.done(detail);
    }

    private JsonObject catalogueNow(JsonObject original, Job job) throws Exception {
        JsonObject post = original;
        try {
            JsonObject verified = Protocol.verifyPackage(repo.packageDir(post), false);
            return Protocol.verifyContentIndex(repo.packageDir(post), verified.getAsJsonObject("content_index"));
        } catch (Exception ignored) { }
        if (!new File(repo.packageDir(post), "config/post.json").isFile()) post = fetchKnown(post, PREVIEW_PATHS, false, job);
        JsonObject verified = Protocol.verifyPackage(repo.packageDir(post), false);
        JsonObject descriptor = verified.getAsJsonObject("content_index");
        long size = decimalLong(text(descriptor, "size"));
        if (size > Protocol.LOCAL_METADATA_CAP) throw new IOException("The content catalogue exceeds this client's 16 MiB local parser budget.");
        List<String> wanted = new ArrayList<>(PREVIEW_PATHS); wanted.add("content/index.json");
        JsonObject incoming = fetchKnown(post, wanted, false, job);
        JsonObject catalogue = Protocol.verifyContentIndex(repo.packageDir(incoming), incoming.getAsJsonObject("content_index"));
        incoming.addProperty("status", "Content catalogue verified"); repo.registerPost(incoming); return catalogue;
    }

    private JsonObject fetchKnown(JsonObject post, List<String> wanted, boolean full, Job job) throws Exception {
        JsonObject record = null; String hash = text(post, "infohash");
        if (!hash.matches("[0-9a-f]{64}")) {
            job.progress("Resolving the post's signed DHT pointer");
            record = lookup(text(post, "search_key"), text(post, "network_id"), text(post, "author_id"), job);
            if (record == null) throw new IOException("No pointer was found at this time. The local post record has been preserved.");
            hash = text(record.getAsJsonObject("v"), "infohash");
        } else if (post.has("lookup_record")) {
            record = post.getAsJsonObject("lookup_record");
            DhtClient.validate(record, text(post, "search_key"));
        }
        JsonObject channel = requiredChannel(text(post, "channel_id"));
        return fetchAndImport(hash, channel, record, text(post, "index"), text(post, "search_key"), wanted, full, job);
    }

    private JsonObject fetchAndImport(String infohash, JsonObject channel, JsonObject record, String expectedIndex, String expectedSearchKey,
            List<String> wanted, boolean full, Job job) throws Exception {
        requireHex(infohash, 64, "v2 infohash"); job.check();
        if (channel.has("id")) cache.enforce(text(channel, "id"), selectedPost());
        File stage = new File(repo.inboxDir, "transfer-" + UUID.randomUUID());
        if (!stage.mkdirs()) throw new IOException("Cannot allocate transfer staging directory.");
        try {
            long allowed = cache.budget(channel, stage);
            job.progress("Fetching torrent metadata and selected files");
            File packageRoot = engine().fetch(infohash, stage, wanted, allowed, status -> {
                try { job.check(); job.progress(status); } catch (Exception ex) { throw new TransferCancelled(ex); }
            });
            job.check();
            if (!packageRoot.getCanonicalFile().equals(stage.getCanonicalFile()) && !packageRoot.getCanonicalPath().startsWith(stage.getCanonicalPath() + File.separator)) throw new IOException("Torrent returned a package outside its staging directory.");
            if (CacheManager.size(stage) > allowed) throw new IOException("Transfer exceeded its reserved cache budget.");
            JsonObject verified = Protocol.verifyPackage(packageRoot, full);
            PostLinks.requireIdentity(verified, text(channel, "network_id"), text(channel, "author_id"), expectedSearchKey);
            if (expectedIndex != null && !expectedIndex.isEmpty() && !expectedIndex.equals(text(verified, "index"))) throw new IOException("Downloaded package has a different post index.");
            if (record != null) assertPointer(record, verified, infohash);
            String destinationId = text(verified, "network_id") + "." + text(verified, "author_id") + "." + text(verified, "search_key");
            long mergedBytes = mergedSize(new File(repo.packagesDir, destinationId), packageRoot);
            if (mergedBytes > number(channel, "post_limit_bytes", 268435456L)) throw new IOException("The cached post plus this transfer exceeds its per-post cache budget.");
            File catalogue = new File(packageRoot, "content/index.json");
            JsonObject validatedCatalogue = null;
            if (catalogue.exists()) validatedCatalogue = Protocol.verifyContentIndex(packageRoot, verified.getAsJsonObject("content_index"));
            if (wanted != null && wanted.contains("content/index.json") && validatedCatalogue == null) throw new IOException("The requested content catalogue is missing from the torrent.");
            if (wanted != null) for (String requested : wanted) {
                if (!requested.startsWith("content/") || requested.endsWith("/") || "content/index.json".equals(requested)) continue;
                JsonObject declaration = null;
                if (validatedCatalogue != null) for (JsonElement item : validatedCatalogue.getAsJsonArray("files"))
                    if (requested.equals(text(item.getAsJsonObject(), "path"))) declaration = item.getAsJsonObject();
                if (declaration == null || !matches(safeFile(packageRoot, requested), declaration)) throw new IOException("The selected content file failed its catalogue hash check.");
            }
            JsonObject incoming = repo.importPackage(packageRoot, full);
            incoming.addProperty("infohash", infohash); if (record != null) incoming.add("lookup_record", record.deepCopy());
            incoming.addProperty("status", full ? "Publication verified" : "Preview verified"); repo.registerPost(incoming);
            return incoming;
        } finally {
            if (stage.getCanonicalPath().startsWith(repo.inboxDir.getCanonicalPath() + File.separator)) CacheManager.removeTree(stage);
        }
    }

    private JsonObject lookup(String target, String network, String author, Job job) throws Exception {
        requireHex(target, 40, "search key"); job.check(); DhtClient client = new DhtClient(); JsonObject record;
        ACTIVE_DHT.add(client);
        try { record = client.lookup(target); } finally { ACTIVE_DHT.remove(client); }
        job.check();
        if (record == null) return null;
        JsonObject value = record.getAsJsonObject("v");
        if (value == null || !"NeverMute/lookup/v1".equals(text(value, "protocol")) || !"bittorrent-v2".equals(text(value, "torrent_type")))
            throw new IOException("Unsupported DHT pointer format.");
        requireHex(text(value, "network_id"), 64, "network ID"); requireHex(text(value, "author_id"), 64, "author ID");
        requireHex(text(value, "infohash"), 64, "v2 infohash"); requireHex(text(value, "lookup_salt"), 64, "lookup salt");
        if (!target.equals(text(value, "search_key")) || !text(record, "salt").equals(text(value, "lookup_salt"))) throw new IOException("DHT pointer address mismatch.");
        if (network != null && !network.isEmpty() && !network.equals(text(value, "network_id"))) throw new IOException("DHT pointer belongs to another network.");
        if (author != null && !author.isEmpty() && !author.equals(text(value, "author_id"))) throw new IOException("DHT pointer belongs to another author.");
        if (!Protocol.sha256(Protocol.unhex(text(record, "k"))).equals(text(value, "author_id"))) throw new IOException("DHT public key does not match the author.");
        BigInteger index = decimal(text(value, "post_index"));
        if (index.compareTo(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.valueOf(2))) > 0) throw new IOException("Invalid DHT post index.");
        if (number(record, "seq", -1) != 1) throw new IOException("This pointer changes a fixed publication. The client will not silently replace it.");
        return record;
    }

    private static void assertPointer(JsonObject record, JsonObject post, String infohash) throws IOException {
        JsonObject value = record.getAsJsonObject("v");
        for (String key : Arrays.asList("network_id", "author_id", "search_key", "lookup_salt"))
            if (!text(value, key).equals(text(post, key))) throw new IOException("Downloaded publication does not match its signed pointer.");
        if (!text(value, "post_index").equals(text(post, "index")) || !text(value, "infohash").equals(infohash) || !text(record, "k").equals(text(post, "public_key")))
            throw new IOException("Downloaded publication identity does not match its signed pointer.");
    }

    private JsonObject knownPost(JsonObject record) {
        JsonObject value = record.getAsJsonObject("v"); JsonObject post = new JsonObject();
        for (String key : Arrays.asList("network_id", "author_id", "search_key", "lookup_salt", "infohash")) post.add(key, value.get(key));
        post.addProperty("public_key", text(record, "k")); post.addProperty("index", text(value, "post_index"));
        String channel = text(post, "network_id") + "." + text(post, "author_id"); String id = channel + "." + text(post, "search_key");
        post.addProperty("id", id); post.addProperty("channel_id", channel); post.addProperty("title", "Post #" + text(post, "index"));
        post.addProperty("path", new File(repo.packagesDir, id).getAbsolutePath()); post.addProperty("status", "Known · not cached");
        post.add("lookup_record", record.deepCopy()); return post;
    }

    private JsonObject channelOrDefaults(String network, String author) {
        JsonObject existing = repo.channel(network + "." + author); if (existing != null) return existing;
        JsonObject channel = new JsonObject(); channel.addProperty("id", network + "." + author);
        channel.addProperty("network_id", network == null ? "" : network); channel.addProperty("author_id", author == null ? "" : author);
        channel.addProperty("post_limit_bytes", 268435456L); channel.addProperty("cache_limit_bytes", 1073741824L); return channel;
    }
    private JsonObject requiredPost(String id) throws IOException { JsonObject p = repo.post(id); if (p == null) throw new IOException("Post was not found on this device."); return p; }
    private JsonObject requiredChannel(String id) throws IOException { JsonObject c = repo.channel(id); if (c == null) throw new IOException("Channel was not found on this device."); return c; }
    private String selectedPost() { synchronized (repo) { return text(repo.state.getAsJsonObject("ui"), "post"); } }

    private TorrentEngine engine() throws Exception {
        if (PAUSED.get()) throw new IOException("Transfers are paused. Choose Resume in Downloads.");
        synchronized (ENGINE_LOCK) {
            try {
                if (sharedEngine == null) sharedEngine = new TorrentEngine(new File(repo.rootDir, "transport"));
                sharedEngine.start(); return sharedEngine;
            } catch (LinkageError ex) { sharedEngine = null; throw new IOException("The native torrent library could not load on this device: " + ex.getMessage(), ex); }
        }
    }

    private interface Action { void run(Job job) throws Exception; }
    private void enqueue(String operation, String target, JsonObject args, String title, Consumer<String> progress, Consumer<Exception> error, Action action) {
        String id = operation + ":" + Protocol.sha256(target.getBytes(StandardCharsets.UTF_8));
        synchronized (ENGINE_LOCK) { if (!ACTIVE.add(id)) { deliver(error, new IOException("This operation is already queued.")); return; } }
        long epoch = EPOCH.get(); Job job = new Job(id, operation, args.deepCopy(), title, epoch, progress);
        try {
            if (PAUSED.get()) throw new IOException("Transfers are paused. Choose Resume in Downloads.");
            job.store("Queued", "Waiting for the transfer worker"); TransferService.begin(context, title);
        } catch (Exception ex) { ACTIVE.remove(id); deliver(error, ex); return; }
        repo.worker.execute(() -> {
            try {
                job.check(); job.store("Running", title); action.run(job);
                if (!job.finished) job.done("Operation completed");
            } catch (Exception ex) {
                Exception actual = ex instanceof TransferCancelled && ex.getCause() instanceof Exception ? (Exception)ex.getCause() : ex;
                String status = PAUSED.get() || epoch != EPOCH.get() ? "Paused" : "Failed";
                try { job.store(status, safeMessage(actual)); } catch (Exception ignored) { }
                deliver(error, actual);
            } finally {
                ACTIVE.remove(id);
                synchronized (ENGINE_LOCK) {
                    if (ACTIVE.isEmpty() && SEEDING.isEmpty()) {
                        if (sharedEngine != null) { try { sharedEngine.stop(); } catch (Exception ignored) {} sharedEngine = null; }
                        TransferService.finish(context);
                    }
                }
            }
        });
    }

    private final class Job {
        final String id, operation, title; final JsonObject arguments; final long epoch; final Consumer<String> listener;
        long lastUpdate; boolean finished;
        Job(String id, String operation, JsonObject arguments, String title, long epoch, Consumer<String> listener) {
            this.id=id; this.operation=operation; this.arguments=arguments; this.title=title; this.epoch=epoch; this.listener=listener;
        }
        void check() throws IOException { if (PAUSED.get() || EPOCH.get() != epoch || Thread.currentThread().isInterrupted()) throw new IOException("Transfer paused; the same publication can be retried."); }
        void progress(String message) throws Exception {
            check(); long now=System.currentTimeMillis(); if (now-lastUpdate<1200) return; lastUpdate=now;
            store("Running", message); TransferService.update(context, message); deliver(listener, message);
        }
        void done(String message) throws Exception { finish("Complete", message); }
        void finish(String status, String message) throws Exception { check(); finished=true; store(status,message); TransferService.update(context,message); deliver(listener,message); }
        void store(String status, String detail) throws Exception {
            synchronized (repo) {
                repo.putJob(id,title,status,detail);
                for (JsonElement e:repo.jobs()) if(id.equals(text(e.getAsJsonObject(),"id"))) {
                    JsonObject record=e.getAsJsonObject(); record.addProperty("operation",operation); record.add("arguments",arguments.deepCopy()); break;
                }
                repo.save();
            }
        }
    }

    private static final class TransferCancelled extends RuntimeException { TransferCancelled(Exception cause) { super(cause); } }
    private static <T> void deliver(Consumer<T> consumer,T value) { if(consumer!=null)MAIN.post(()->consumer.accept(value)); }
    private static String safeMessage(Exception e) { String value=e.getMessage(); return value==null?e.getClass().getSimpleName():value; }
    private static void assertSamePost(JsonObject expected,JsonObject actual)throws IOException {
        for(String key:Arrays.asList("network_id","author_id","public_key","index","search_key")) if(!text(expected,key).equals(text(actual,key)))throw new IOException("Local package does not match its post record.");
    }
    private static void requireHex(String value,int length,String name)throws IOException { if(value==null||value.length()!=length||!value.matches("[0-9a-f]+"))throw new IOException("Invalid "+name+"."); }
    private static BigInteger decimal(String value)throws IOException { if(value==null||value.length()>64||!value.matches("0|[1-9][0-9]*"))throw new IOException("Invalid decimal value.");return new BigInteger(value); }
    private static long decimalLong(String value)throws IOException { BigInteger parsed=decimal(value);if(parsed.bitLength()>63)throw new IOException("This file exceeds the local addressable size.");return parsed.longValue(); }
    private static String nextIndex(String value) { try{return new BigInteger(value).add(BigInteger.ONE).toString();}catch(Exception ex){return "";} }
    private static File safeFile(File directory,String path)throws Exception { Protocol.validatePath(path);File file=new File(directory,path);if(!file.getCanonicalPath().startsWith(directory.getCanonicalPath()+File.separator))throw new IOException("Unsafe file path.");return file; }
    private static boolean matches(File file,JsonObject descriptor)throws Exception { return file.isFile()&&!Files.isSymbolicLink(file.toPath())&&file.length()==decimalLong(text(descriptor,"size"))&&Protocol.sha256File(file).equals(text(descriptor,"sha256")); }
    private static long mergedSize(File existing, File incoming) throws Exception {
        long total = CacheManager.size(existing);
        return mergeSize(existing, incoming, incoming, total);
    }
    private static long mergeSize(File existing, File incomingRoot, File current, long total) throws Exception {
        if (Files.isSymbolicLink(current.toPath())) throw new IOException("Symbolic links are not allowed in a cached package.");
        if (current.isDirectory()) {
            File[] children=current.listFiles(); if(children==null)throw new IOException("Cannot inspect incoming files.");
            for(File child:children)total=mergeSize(existing,incomingRoot,child,total);
            return total;
        }
        String path=incomingRoot.toPath().relativize(current.toPath()).toString().replace(File.separatorChar,'/');
        File replaced=safeFile(existing,path);long old=replaced.isFile()?replaced.length():0;
        return CacheRules.sum(Math.max(0,total-old),current.length());
    }
    private boolean autoConnectionAllowed(JsonObject channel) {
        if(channel.has("wifi_only")&&!bool(channel,"wifi_only"))return true;
        ConnectivityManager manager=(ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if(manager==null||manager.getActiveNetwork()==null)return false;NetworkCapabilities caps=manager.getNetworkCapabilities(manager.getActiveNetwork());
        return caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }
    private static final class Candidate { final String key,index;Candidate(String key,String index){this.key=key;this.index=index;} }
    private static void addCandidate(ArrayDeque<Candidate> queue,String key,String index){if(key!=null&&key.matches("[0-9a-f]{40}"))queue.addLast(new Candidate(key,index));}
    private static void addHistoryCandidates(ArrayDeque<Candidate> queue,JsonObject verified) {
        JsonObject links=verified.getAsJsonObject("links");if(links==null)return;
        JsonArray previous=links.getAsJsonArray("previous");if(previous!=null)for(int i=previous.size()-1;i>=0;i--){JsonObject ref=previous.get(i).getAsJsonObject();addCandidate(queue,text(ref,"search_key"),text(ref,"index"));}
        JsonObject root=links.getAsJsonObject("root");if(root!=null)addCandidate(queue,text(root,"search_key"),"0");
    }
    private static final class Link { String network="",author="",target,infohash; }
    private static Link parseLink(String encoded)throws Exception {
        PostLinks.Parsed parsed=PostLinks.parse(encoded);Link result=new Link();
        result.network=parsed.networkId;result.author=parsed.authorId;result.target=parsed.hasIdentity()?parsed.searchKey:null;result.infohash=parsed.infohash;
        return result;
    }
}
