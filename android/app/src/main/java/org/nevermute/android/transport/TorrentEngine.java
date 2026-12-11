package org.nevermute.android.transport;

import com.frostwire.jlibtorrent.*;
import com.google.gson.JsonObject;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

/** Real libtorrent v2 transport. All blocking operations belong on a worker thread. */
public final class TorrentEngine {
    public interface Progress { void update(String message); }
    private final File stateDir;
    private volatile SessionManager session;
    private volatile boolean cancelled;
    private volatile long sessionEpoch;
    private final List<TcpEndpoint> directPeers = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final long TRANSFER_TIMEOUT_MS = 180_000L;
    private static final int METADATA_LIMIT = 2 * 1024 * 1024;

    public TorrentEngine(File stateDir) { this.stateDir = stateDir; }
    /** Optional peer hint, useful on a LAN and for testing; it is not an aggregator. */
    public void addDirectPeer(String host, int port) { directPeers.add(new TcpEndpoint(host, port)); }
    public int listenPort() { SessionManager manager = session; return manager == null ? 0 : manager.listenPort(); }
    /** Changes only when the native session starts or stops; safe to read without JNI. */
    public long sessionEpoch() { return sessionEpoch; }

    /**
     * Samples an existing v2 torrent without starting a session or discovering peers.
     * Seeds and peers are connected remote peers, never a global swarm population.
     * local_seeding additionally requires an unpaused, error-free complete local torrent.
     * Callers must ignore the zero defaults when status_available is false.
     */
    public synchronized JsonObject swarmStatus(String fullV2Infohash) {
        JsonObject result = new JsonObject();
        result.addProperty("status_available", false);
        result.addProperty("connected_seeds", 0);
        result.addProperty("connected_peers", 0);
        result.addProperty("local_seeding", false);
        result.addProperty("sampled_at", System.currentTimeMillis());
        result.addProperty("session_epoch", sessionEpoch);
        result.addProperty("reason", "session_inactive");
        if (fullV2Infohash == null || !fullV2Infohash.matches("[0-9a-fA-F]{64}")) {
            result.addProperty("reason", "invalid_infohash");
            return result;
        }
        SessionManager manager = session;
        if (manager == null || cancelled) return result;
        try {
            if (!manager.isRunning()) return result;
            TorrentHandle handle = manager.find(new Sha256Hash(fullV2Infohash));
            if (handle == null || !handle.isValid()) {
                result.addProperty("reason", "torrent_inactive");
                return result;
            }
            TorrentStatus status = handle.status(true); // bypass the wrapper's 500 ms status cache
            boolean paused = manager.isPaused() || status.flags().and_(TorrentFlags.PAUSED).nonZero();
            boolean error = status.errorCode().isError();
            if (paused || error) {
                result.addProperty("reason", error ? "torrent_error" : "paused");
                return result;
            }
            result.addProperty("connected_seeds", Math.max(0, status.numSeeds()));
            result.addProperty("connected_peers", Math.max(0, status.numPeers()));
            result.addProperty("local_seeding", status.isSeeding());
            result.addProperty("reason", status.hasMetadata() ? "active" : "metadata");
            result.addProperty("status_available", true);
        } catch (RuntimeException | LinkageError ex) {
            // A transfer can remove its handle between find() and status(). Never reuse old counts.
            result.addProperty("connected_seeds", 0);
            result.addProperty("connected_peers", 0);
            result.addProperty("local_seeding", false);
            result.addProperty("status_available", false);
            result.addProperty("reason", "native_status_error");
        }
        return result;
    }

    public synchronized void start() throws IOException {
        if (session != null && session.isRunning()) return;
        if (!stateDir.exists() && !stateDir.mkdirs()) throw new IOException("Cannot create torrent state directory");
        cancelled = false;
        SettingsPack settings = new SettingsPack();
        settings.setEnableDht(true);
        settings.setEnableLsd(true);
        settings.setMaxMetadataSize(METADATA_LIMIT);
        settings.setDhtBootstrapNodes("router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881");
        settings.connectionsLimit(80).activeDownloads(3).activeSeeds(20).userAgent("NeverMute/0.1")
                .listenInterfaces("0.0.0.0:0,[::]:0");
        SessionManager manager = new SessionManager();
        manager.start(new SessionParams(settings));
        session = manager;
        sessionEpoch++;
    }

    public synchronized void stop() {
        cancelled = true;
        SessionManager manager = session;
        session = null;
        if (manager != null) { sessionEpoch++; manager.stop(); }
    }

    public JsonObject createTorrent(File packageDir, File torrentOut) throws Exception {
        start();
        if (!packageDir.isDirectory()) throw new IOException("Publication directory does not exist");
        TorrentBuilder.Result result = new TorrentBuilder().path(packageDir)
                .flags(TorrentBuilder.V2_ONLY).pieceSize(16384).creator("NeverMute Android 0.1")
                .addNode(new Pair<>("router.bittorrent.com", 6881))
                .addNode(new Pair<>("dht.transmissionbt.com", 6881)).generate();
        byte[] bytes = result.entry().bencode();
        if (torrentOut.getParentFile() != null) torrentOut.getParentFile().mkdirs();
        Files.write(torrentOut.toPath(), bytes);
        try (TorrentInfo info = new TorrentInfo(bytes)) {
            if (info.infoHashV2().isAllZeros()) throw new IOException("Torrent builder did not produce a v2 infohash");
            JsonObject out = new JsonObject();
            out.addProperty("infohash", info.infoHashV2().toHex());
            out.addProperty("torrent", torrentOut.getAbsolutePath());
            out.addProperty("magnet", info.makeMagnetUri());
            return out;
        }
    }

    public void seed(File torrentFile, File dataRoot) throws Exception {
        start();
        SessionManager manager = session;
        TorrentInfo info = new TorrentInfo(torrentFile);
        TorrentHandle existing = manager.find(info);
        if (existing != null && existing.isValid()) { existing.resume(); return; }
        manager.download(info, dataRoot);
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            checkCancelled(manager);
            TorrentHandle handle = manager.find(info);
            if (handle != null && handle.isValid()) {
                TorrentStatus status = handle.status();
                if (status.errorCode().isError()) throw new IOException(status.errorCode().message());
                if (status.isSeeding()) { handle.forceDHTAnnounce(); return; }
            }
            Thread.sleep(250);
        }
        throw new IOException("Torrent was added but its local files have not finished verification; retry seeding");
    }

    /** wantedPaths null means all files; trailing / denotes a prefix inside the package. */
    public File fetch(String fullV2Infohash, File dest, List<String> wantedPaths,
                      long maxBytes, Progress progress) throws Exception {
        if (!fullV2Infohash.matches("[0-9a-fA-F]{64}")) throw new IOException("Expected a full BitTorrent v2 infohash");
        if (maxBytes <= 0) throw new IOException("Download budget must be positive");
        start();
        SessionManager manager = session;
        if (!dest.exists() && !dest.mkdirs()) throw new IOException("Cannot create download directory");
        Sha256Hash hash = new Sha256Hash(fullV2Infohash);
        TorrentHandle handle = manager.find(hash);
        boolean existing = handle != null && handle.isValid();
        TorrentInfo info;
        if (existing && handle.status().hasMetadata()) {
            info = handle.torrentFileWithHashes();
        } else {
            report(progress, "Finding peers and torrent metadata…");
            info = fetchMetadata(manager, hash, dest, progress);
        }
        if (!info.infoHashV2().equals(hash)) throw new IOException("Torrent metadata does not match the requested v2 infohash");
        FileStorage files = info.files();
        String prefix = packagePrefix(files);
        Priority[] priorities = Priority.array(Priority.IGNORE, files.numFiles());
        // Fresh v2 magnets can obtain missing piece layers from peers during the transfer.
        long metadataBytes = info.toEntry(true).bencode().length;
        if (metadataBytes > maxBytes) throw new IOException("Torrent metadata alone exceeds the per-post download budget");
        long wantedBytes = metadataBytes;
        int wantedCount = 0;
        Set<String> distinctPaths = new HashSet<>();
        for (int i = 0; i < files.numFiles(); i++) {
            if (files.padFileAt(i)) continue;
            String path = safeRelative(files.filePath(i));
            if (!distinctPaths.add(path) || files.fileFlags(i).and_(FileStorage.FLAG_SYMLINK).nonZero()) throw new IOException("Duplicate or symbolic-link torrent path");
            String inner = prefix.isEmpty() ? path : path.substring(prefix.length());
            if (matches(inner, wantedPaths)) {
                long size = files.fileSize(i);
                if (size < 0 || size > maxBytes - wantedBytes) throw new IOException("Selected files exceed the per-post download budget");
                wantedBytes += size;
                priorities[i] = Priority.NORMAL;
                wantedCount++;
            }
        }
        if (wantedCount == 0) throw new IOException("The torrent contains none of the requested files");
        if (dest.getUsableSpace() < wantedBytes + Math.min(maxBytes, 4 * 1024 * 1024L)) throw new IOException("Not enough free storage for this download");
        Priority[] original = null;
        boolean added = false;
        try {
            handle = manager.find(hash);
            if (handle == null || !handle.isValid()) {
                // The 2.1.3.2 SessionManager convenience overload only applies priorities
                // to an existing handle. Set them on params before adding a fresh torrent.
                AddTorrentParams params = new AddTorrentParams();
                params.torrentInfo(info);
                params.savePath(dest.getAbsolutePath());
                params.filePriorities(priorities);
                params.peers(new ArrayList<>(directPeers));
                params.flags(params.flags().and_(TorrentFlags.UPLOAD_MODE.inv())
                        .and_(TorrentFlags.PAUSED.inv()).and_(TorrentFlags.AUTO_MANAGED.inv()));
                new SessionHandle(manager.swig()).asyncAddTorrent(params);
                added = true;
                long addDeadline = System.currentTimeMillis() + 15_000;
                do {
                    checkCancelled(manager);
                    handle = manager.find(hash);
                    if (handle != null && handle.isValid()) break;
                    Thread.sleep(150);
                } while (System.currentTimeMillis() < addDeadline);
                if (handle == null || !handle.isValid()) throw new IOException("Torrent could not be added to the transfer session");
            } else {
                original = handle.filePriorities();
                handle.prioritizeFiles(priorities);
            }
            handle.resume();
            for (TcpEndpoint peer : directPeers) handle.connectPeer(peer);
            long deadline = System.currentTimeMillis() + TRANSFER_TIMEOUT_MS;
            long lastDone = -1;
            while (System.currentTimeMillis() < deadline) {
                checkCancelled(manager);
                TorrentStatus status = handle.status();
                if (status.errorCode().isError()) throw new IOException(status.errorCode().message());
                long[] fileProgress = handle.fileProgress();
                boolean done = fileProgress.length >= files.numFiles();
                long received = metadataBytes;
                for (int i = 0; i < priorities.length; i++) if (priorities[i] != Priority.IGNORE) {
                    long bytes = i < fileProgress.length ? fileProgress[i] : 0;
                    received += bytes;
                    if (bytes < files.fileSize(i)) done = false;
                }
                if (received != lastDone) { report(progress, "Downloading " + received + " / " + wantedBytes + " bytes; " + status.numPeers() + " peers"); lastDone = received; }
                if (diskUsage(dest, maxBytes) > maxBytes) { handle.pause(); throw new IOException("Transfer reached the per-post disk budget"); }
                if (done) {
                    handle.flushCache();
                    // Existing owned torrents remain in their original location. Copy requested
                    // files to staging so the controller can delete staging without deleting a seed.
                    File sourceBase = new File(handle.savePath());
                    if (!sourceBase.getCanonicalFile().equals(dest.getCanonicalFile())) {
                        for (int i = 0; i < priorities.length; i++) if (priorities[i] != Priority.IGNORE) {
                            String relative = safeRelative(files.filePath(i));
                            File source = inside(sourceBase, relative), target = inside(dest, relative);
                            target.getParentFile().mkdirs();
                            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                    return prefix.isEmpty() ? dest : inside(dest, prefix.substring(0, prefix.length() - 1));
                }
                Thread.sleep(500);
            }
            throw new IOException("Download timed out before the requested files were complete. Retry when more peers are available.");
        } finally {
            if (manager == session && manager.isRunning() && handle != null && handle.isValid()) {
                if (added) manager.remove(handle); // never request delete-files
                else if (original != null) handle.prioritizeFiles(original);
            }
        }
    }

    private void checkCancelled(SessionManager manager) throws InterruptedIOException {
        if (cancelled || manager != session || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Transfer paused or cancelled");
    }
    /** Uses the v2 info_hash_t directly instead of the helper's legacy hash/alert matching. */
    private TorrentInfo fetchMetadata(SessionManager manager, Sha256Hash hash, File dest, Progress progress) throws Exception {
        TorrentHandle handle = manager.find(hash);
        if (handle == null || !handle.isValid()) {
            AddTorrentParams params = new AddTorrentParams();
            params.setInfoHashes(new InfoHash(hash));
            params.savePath(dest.getAbsolutePath());
            params.flags(params.flags().or_(TorrentFlags.UPLOAD_MODE)
                    .and_(TorrentFlags.PAUSED.inv()).and_(TorrentFlags.AUTO_MANAGED.inv()));
            params.peers(new ArrayList<>(directPeers));
            new SessionHandle(manager.swig()).asyncAddTorrent(params);
        }
        TorrentInfo result = null;
        long deadline = System.currentTimeMillis() + 60_000;
        long lastConnect = 0;
        try {
            while (System.currentTimeMillis() < deadline) {
                checkCancelled(manager);
                handle = manager.find(hash);
                if (handle != null && handle.isValid()) {
                    TorrentStatus status = handle.status();
                    if (status.errorCode().isError()) throw new IOException(status.errorCode().message());
                    if (status.hasMetadata()) {
                        result = handle.torrentFileWithHashes();
                        if (result == null) result = handle.torrentFile();
                        if (result == null || !result.infoHashV2().equals(hash)) throw new IOException("Torrent metadata has a different v2 hash");
                        break;
                    }
                    if (System.currentTimeMillis() - lastConnect > 1500) {
                        handle.resume();
                        for (TcpEndpoint peer : directPeers) handle.connectPeer(peer);
                        lastConnect = System.currentTimeMillis();
                        report(progress, "Finding torrent metadata; " + status.numPeers() + " peers");
                    }
                }
                Thread.sleep(200);
            }
            if (result == null) throw new IOException("Torrent metadata was not found. The author may be offline; try again later.");
            return result;
        } finally {
            // Upload mode prevents payload downloads before file paths and budgets are checked.
            // Re-add with the final priorities after removing the temporary metadata handle.
            if (manager == session && manager.isRunning() && handle != null && handle.isValid()) {
                manager.remove(handle);
                long removeDeadline = System.currentTimeMillis() + 3000;
                while (System.currentTimeMillis() < removeDeadline) {
                    TorrentHandle remaining = manager.find(hash);
                    if (remaining == null || !remaining.isValid()) break;
                    Thread.sleep(30);
                }
            }
        }
    }
    private static void report(Progress progress, String text) { if (progress != null) progress.update(text); }
    private static boolean matches(String path, List<String> wanted) {
        if (wanted == null) return true;
        for (String p : wanted) if (p.endsWith("/") ? path.startsWith(p) : path.equals(p)) return true;
        return false;
    }
    private static String packagePrefix(FileStorage files) throws IOException {
        String candidate = null;
        for (int i = 0; i < files.numFiles(); i++) {
            if (files.padFileAt(i)) continue;
            String path = safeRelative(files.filePath(i));
            int slash = path.indexOf('/');
            if (slash < 0 || path.startsWith("config/") || path.startsWith("preview/") || path.startsWith("content/")) return "";
            String next = path.substring(0, slash + 1);
            if (candidate != null && !candidate.equals(next)) return "";
            candidate = next;
        }
        return candidate == null ? "" : candidate;
    }
    private static String safeRelative(String path) throws IOException {
        return normalizeNativePath(path, File.separatorChar);
    }
    /** FileStorage uses platform filesystem separators, whereas package descriptors use '/'. */
    static String normalizeNativePath(String original, char nativeSeparator) throws IOException {
        if (original == null) throw new IOException("Unsafe torrent path: null");
        String path = nativeSeparator == '\\' ? original.replace('\\', '/') : original;
        if (path.isEmpty() || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0 || path.indexOf(':') >= 0) throw new IOException("Unsafe torrent path: " + original);
        for (String segment : path.split("/", -1)) if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) throw new IOException("Unsafe torrent path: " + original);
        return path;
    }
    private static File inside(File base, String path) throws IOException {
        File result = new File(base, safeRelative(path));
        String root = base.getCanonicalPath() + File.separator;
        if (!result.getCanonicalPath().startsWith(root)) throw new IOException("Torrent path escapes download directory");
        return result;
    }
    private static long diskUsage(File file, long limit) throws IOException {
        if (Files.isSymbolicLink(file.toPath())) throw new IOException("Symbolic link in download staging");
        if (!file.isDirectory()) return file.length();
        long total = 0; File[] children = file.listFiles();
        if (children != null) for (File child : children) { long size = diskUsage(child, limit - total); if (size > limit - total) return limit + 1; total += size; }
        return total;
    }
}
