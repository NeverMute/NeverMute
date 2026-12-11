package org.nevermute.android;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.nevermute.android.ClientRepository.*;

/** Evicts disposable followed-channel files; never keys, drafts, or owned packages. */
public final class CacheManager {
    private final ClientRepository repo;
    public CacheManager(ClientRepository repo) { this.repo = repo; }

    public synchronized long used() throws IOException {
        long total = size(repo.inboxDir);
        for (JsonElement entry : repo.posts()) {
            JsonObject post = entry.getAsJsonObject();
            if (disposable(post)) total = CacheRules.sum(total, size(repo.packageDir(post)));
        }
        return total;
    }

    public synchronized long channelUsed(String channelId) throws IOException {
        long total = 0;
        for (JsonObject post : repo.channelPosts(channelId))
            if (disposable(post)) total = CacheRules.sum(total, size(repo.packageDir(post)));
        return total;
    }

    public synchronized long budget(JsonObject channel, File destination) throws IOException {
        long existing = size(destination);
        long perPost = number(channel, "post_limit_bytes", 268435456L);
        long channelFree = CacheRules.remaining(number(channel, "cache_limit_bytes", 1073741824L), channelUsed(text(channel,"id")));
        long globalFree = CacheRules.remaining(number(repo.state,"global_cache_limit_bytes",2147483648L), used());
        long diskFree = Math.max(0, repo.rootDir.getUsableSpace() - 64L * 1024 * 1024);
        // Allow existing destination bytes, but reserve two copies for staging + verified import.
        long additional = Math.min(Math.min(channelFree, globalFree), diskFree) / 2;
        long allowed = Math.min(perPost, CacheRules.sum(existing, additional));
        if (allowed <= existing && existing == 0) throw new IOException("Cache budget is full. Free space or increase the cache limit.");
        return allowed;
    }

    public synchronized void enforce(String channelId, String protectedPostId) throws Exception {
        JsonObject channel = repo.channel(channelId);
        if (channel == null || bool(channel,"owned")) return;
        List<JsonObject> posts = repo.channelPosts(channelId);
        long now = System.currentTimeMillis();
        for (int rank=0; rank<posts.size(); rank++) {
            JsonObject post = posts.get(rank);
            if (!disposable(post) || text(post,"id").equals(protectedPostId)) continue;
            if (!CacheRules.keep(value(channel,"cache_mode","latest"), rank, (int)number(channel,"cache_n",24),
                    number(post,"cached_at",0), (int)number(channel,"cache_days",30), now)) {
                deletePackage(repo.packageDir(post));
                post.remove("markdown"); post.remove("text"); post.remove("short_preview"); post.remove("long_preview");
                post.addProperty("status","Not cached");
            }
        }
        repo.save();
    }

    public synchronized void clear(String channelId, String protectedPostId) throws Exception {
        for (JsonObject post : repo.channelPosts(channelId)) {
            if (!disposable(post) || text(post,"id").equals(protectedPostId)) continue;
            deletePackage(repo.packageDir(post)); post.remove("markdown"); post.remove("text"); post.remove("short_preview"); post.remove("long_preview"); post.addProperty("status","Not cached");
        }
        repo.save();
    }

    private boolean disposable(JsonObject post) {
        JsonObject channel = repo.channel(text(post,"channel_id"));
        return !bool(post,"owned") && !bool(post,"sample") && !bool(channel,"owned");
    }
    private void deletePackage(File file) throws IOException {
        String root = repo.packagesDir.getCanonicalPath() + File.separator;
        if (!file.getCanonicalPath().startsWith(root)) throw new IOException("Refusing cache cleanup outside package storage.");
        removeTree(file);
    }
    public static long size(File file) throws IOException {
        if (!file.exists()) return 0;
        if (Files.isSymbolicLink(file.toPath())) throw new IOException("Symbolic links are not allowed in the cache.");
        if (file.isFile()) return file.length();
        long total=0; File[] children=file.listFiles();
        if(children!=null) for(File child:children) total=CacheRules.sum(total,size(child));
        return total;
    }
    public static void removeTree(File file) throws IOException {
        if (!file.exists()) return;
        if (Files.isSymbolicLink(file.toPath())) { Files.delete(file.toPath()); return; }
        File[] children=file.listFiles(); if(children!=null)for(File child:children)removeTree(child);
        Files.deleteIfExists(file.toPath());
    }
}
