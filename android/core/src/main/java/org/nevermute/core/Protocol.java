package org.nevermute.core;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.Strictness;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/** Platform-independent implementation of NeverMute's proposed v1 package profile. */
public final class Protocol {
    private Protocol() {}
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] POST_DOMAIN = utf8("NeverMute/post/v1\0");
    private static final byte[] PACKAGE_DOMAIN = utf8("NeverMute/package/v1\0");
    private static final byte[] DISCOVERY_DOMAIN = utf8("NeverMute/discovery/v1\0");
    private static final long MAX_SAFE_INTEGER = 9007199254740991L;
    public static final int LOCAL_METADATA_CAP = 16 * 1024 * 1024;

    public static JsonObject defaultNetwork() {
        JsonObject n = new JsonObject();
        n.addProperty("protocol", "nevermute"); n.addProperty("config_version", 1);
        n.addProperty("profile", "nevermute-v1"); n.addProperty("name", "NeverMute");
        n.addProperty("serialization", "jcs-utf8");
        n.addProperty("crypto_suite", "ed25519-sha256-hmacsha256-bep44-v1");
        n.addProperty("torrent_type", "bittorrent-v2");
        JsonArray types = new JsonArray(); types.add("root"); types.add("post"); n.add("post_types", types);
        JsonObject kdf = new JsonObject();
        kdf.addProperty("algorithm", "argon2id"); kdf.addProperty("version", 19);
        kdf.addProperty("memory_kib", 65536); kdf.addProperty("iterations", 3);
        kdf.addProperty("parallelism", 4); kdf.addProperty("salt_bytes", 16); kdf.addProperty("output_bytes", 32);
        n.add("channel_kdf", kdf);
        JsonObject limits = new JsonObject();
        limits.addProperty("config_bytes", 32768); limits.addProperty("readme_bytes", 32768);
        limits.addProperty("preview_bytes", 131072); n.add("limits", limits);
        JsonObject p = new JsonObject(); JsonArray formats = new JsonArray();
        formats.add("image/webp"); formats.add("image/jpeg"); formats.add("image/png"); p.add("formats", formats);
        p.addProperty("static_images", true); p.addProperty("title_codepoints", 160);
        p.addProperty("short_codepoints", 200); p.addProperty("long_codepoints", 800);
        p.addProperty("description_bytes", 8192); p.addProperty("text_bytes", 40960);
        JsonObject images = new JsonObject();
        images.add("small", imageLimit(160, 8192)); images.add("medium", imageLimit(320, 24576));
        images.add("large", imageLimit(640, 49152)); p.add("images", images); n.add("preview", p);
        return n;
    }

    private static JsonObject imageLimit(int dimension, int bytes) {
        JsonObject o = new JsonObject(); o.addProperty("max_width", dimension);
        o.addProperty("max_height", dimension); o.addProperty("max_bytes", bytes); return o;
    }

    public static String networkId(JsonObject network) { return sha256(canonicalBytes(network)); }

    /** v1 service JSON uses strings, booleans, null, arrays, and safe integer numbers. */
    public static String canonical(JsonElement value) {
        StringBuilder out = new StringBuilder(); appendCanonical(out, value, 0); return out.toString();
    }
    public static byte[] canonicalBytes(JsonElement value) { return utf8(canonical(value)); }

    private static void appendCanonical(StringBuilder out, JsonElement value, int depth) {
        require(depth <= 32, "JSON nesting exceeds the local parser limit");
        if (value == null || value.isJsonNull()) { out.append("null"); return; }
        if (value.isJsonObject()) {
            out.append('{'); List<String> keys = new ArrayList<>(value.getAsJsonObject().keySet());
            Collections.sort(keys); boolean first = true;
            for (String key : keys) { if (!first) out.append(','); first = false;
                appendString(out, key); out.append(':'); appendCanonical(out, value.getAsJsonObject().get(key), depth + 1); }
            out.append('}'); return;
        }
        if (value.isJsonArray()) {
            out.append('['); boolean first = true;
            for (JsonElement item : value.getAsJsonArray()) { if (!first) out.append(','); first = false;
                appendCanonical(out, item, depth + 1); }
            out.append(']'); return;
        }
        JsonPrimitive p = value.getAsJsonPrimitive();
        if (p.isString()) { appendString(out, p.getAsString()); return; }
        if (p.isBoolean()) { out.append(p.getAsBoolean()); return; }
        try {
            BigInteger number = new BigDecimal(p.getAsString()).toBigIntegerExact();
            require(number.abs().compareTo(BigInteger.valueOf(MAX_SAFE_INTEGER)) <= 0, "Use decimal strings for large JSON numbers");
            out.append(number.toString());
        } catch (ArithmeticException | NumberFormatException ex) { throw invalid("Only safe integer JSON numbers are supported by v1"); }
    }

    private static void appendString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                require(i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1)), "Invalid Unicode surrogate");
                out.append(c).append(value.charAt(++i)); continue;
            }
            require(!Character.isLowSurrogate(c), "Invalid Unicode surrogate");
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\t': out.append("\\t"); break;
                case '\n': out.append("\\n"); break;
                case '\f': out.append("\\f"); break;
                case '\r': out.append("\\r"); break;
                default:
                    if (c < 32) out.append(String.format(Locale.ROOT, "\\u%04x", (int)c)); else out.append(c);
            }
        }
        out.append('"');
    }

    public static JsonObject parseObject(String text) throws IOException {
        JsonReader reader = new JsonReader(new StringReader(text)); reader.setStrictness(Strictness.STRICT);
        JsonElement value = readJson(reader, 0);
        require(reader.peek() == JsonToken.END_DOCUMENT && value.isJsonObject(), "Expected one JSON object");
        return value.getAsJsonObject();
    }

    private static JsonElement readJson(JsonReader r, int depth) throws IOException {
        require(depth <= 32, "JSON nesting exceeds local parser limit");
        switch (r.peek()) {
            case BEGIN_OBJECT:
                JsonObject o = new JsonObject(); r.beginObject();
                while (r.hasNext()) { String name = r.nextName(); require(!o.has(name), "Duplicate JSON property: " + name);
                    o.add(name, readJson(r, depth + 1)); }
                r.endObject(); return o;
            case BEGIN_ARRAY:
                JsonArray a = new JsonArray(); r.beginArray();
                while (r.hasNext()) a.add(readJson(r, depth + 1)); r.endArray(); return a;
            case STRING: return new JsonPrimitive(r.nextString());
            case NUMBER: return new JsonPrimitive(new BigDecimal(r.nextString()));
            case BOOLEAN: return new JsonPrimitive(r.nextBoolean());
            case NULL: r.nextNull(); return JsonNull.INSTANCE;
            default: throw invalid("Invalid JSON token");
        }
    }

    public static String sha256(byte[] bytes) { return hex(digest("SHA-256", bytes)); }
    public static String hex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2]; char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) { chars[i * 2] = digits[(bytes[i] & 255) >>> 4]; chars[i * 2 + 1] = digits[bytes[i] & 15]; }
        return new String(chars);
    }
    public static byte[] unhex(String value) {
        require(value != null && (value.length() & 1) == 0 && value.matches("[0-9a-f]*"), "Expected lowercase hexadecimal");
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }
    private static byte[] fixedHex(String value, int bytes, String name) {
        require(value != null && value.length() == bytes * 2, "Invalid " + name + " length");
        byte[] raw = unhex(value); require(raw.length == bytes, "Invalid " + name + " length"); return raw;
    }

    public static void validateNetwork(JsonObject n) {
        exactKeys(n, set("protocol", "config_version", "profile", "name", "serialization", "crypto_suite", "torrent_type", "post_types", "channel_kdf", "limits", "preview"), Collections.emptySet());
        require("nevermute".equals(string(n, "protocol")), "Unknown network protocol");
        require(number(n, "config_version") == 1 && "nevermute-v1".equals(string(n, "profile")), "Unsupported network profile");
        require("jcs-utf8".equals(string(n, "serialization")), "Unsupported serialization");
        require("ed25519-sha256-hmacsha256-bep44-v1".equals(string(n, "crypto_suite")), "Unsupported crypto suite");
        require("bittorrent-v2".equals(string(n, "torrent_type")), "Unsupported torrent format");
        require(canonical(array(n, "post_types")).equals("[\"root\",\"post\"]"), "Unsupported post types");
        string(n, "name");
        JsonObject kdf = object(n, "channel_kdf");
        exactKeys(kdf, set("algorithm", "version", "memory_kib", "iterations", "parallelism", "salt_bytes", "output_bytes"), Collections.emptySet());
        require("argon2id".equals(string(kdf, "algorithm")) && number(kdf, "version") == 19, "Unsupported password KDF");
        require(number(kdf, "memory_kib") > 0 && number(kdf, "iterations") > 0 && number(kdf, "parallelism") > 0, "Invalid KDF cost");
        require(number(kdf, "salt_bytes") == 16 && number(kdf, "output_bytes") == 32, "Unsupported KDF lengths");
        JsonObject limits = object(n, "limits");
        exactKeys(limits, set("config_bytes", "readme_bytes", "preview_bytes"), Collections.emptySet());
        for (String key : Arrays.asList("config_bytes", "readme_bytes", "preview_bytes"))
            require(number(limits, key) > 0 && number(limits, key) <= LOCAL_METADATA_CAP, "Unsupported local metadata limit: " + key);
        JsonObject p = object(n, "preview");
        exactKeys(p, set("formats", "static_images", "title_codepoints", "short_codepoints", "long_codepoints", "description_bytes", "text_bytes", "images"), Collections.emptySet());
        require(p.get("static_images").isJsonPrimitive() && p.get("static_images").getAsJsonPrimitive().isBoolean(), "Invalid static-image setting");
        for (String key : Arrays.asList("title_codepoints", "short_codepoints", "long_codepoints", "description_bytes", "text_bytes"))
            require(number(p, key) > 0 && number(p, key) <= LOCAL_METADATA_CAP, "Invalid preview limit: " + key);
        require(p.has("formats") && p.get("formats").isJsonArray(), "Missing image formats");
        for (JsonElement format : p.getAsJsonArray("formats"))
            require(Arrays.asList("image/jpeg", "image/png", "image/webp").contains(format.getAsString()), "Unsupported image format");
        exactKeys(object(p, "images"), set("small", "medium", "large"), Collections.emptySet());
        for (String key : Arrays.asList("small", "medium", "large")) {
            JsonObject l = object(object(p, "images"), key);
            exactKeys(l, set("max_width", "max_height", "max_bytes"), Collections.emptySet());
            require(number(l, "max_width") > 0 && number(l, "max_width") <= 8192, "Unsupported image width");
            require(number(l, "max_height") > 0 && number(l, "max_height") <= 8192, "Unsupported image height");
            require(number(l, "max_bytes") > 0 && number(l, "max_bytes") <= LOCAL_METADATA_CAP, "Invalid image byte limit");
        }
    }

    public static JsonObject createIdentity(JsonObject network, String name, String description, String password) {
        validateNetwork(network); require(password != null && !password.isEmpty(), "A channel password is required");
        byte[] seed = new byte[32]; RANDOM.nextBytes(seed);
        byte[] pub = new Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().getEncoded();
        JsonObject kdf = object(network, "channel_kdf");
        require("argon2id".equals(string(kdf, "algorithm")) && number(kdf, "version") == 19, "Unsupported password KDF");
        int memory = (int)number(kdf, "memory_kib"), iterations = (int)number(kdf, "iterations"), parallel = (int)number(kdf, "parallelism");
        require(parallel >= 1 && parallel <= 16 && memory >= 8 * parallel && memory <= 262144 && iterations >= 1 && iterations <= 10, "Unsupported local KDF cost");
        require(number(kdf, "salt_bytes") == 16 && number(kdf, "output_bytes") == 32, "Unsupported KDF lengths");
        byte[] salt = new byte[16]; RANDOM.nextBytes(salt); byte[] secret = new byte[32];
        Argon2BytesGenerator generator = new Argon2BytesGenerator();
        generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(memory)
                .withIterations(iterations).withParallelism(parallel).withSalt(salt).build());
        byte[] passwordBytes = utf8(password); generator.generateBytes(passwordBytes, secret); Arrays.fill(passwordBytes, (byte)0);
        JsonObject identity = new JsonObject(); identity.addProperty("network_id", networkId(network));
        identity.addProperty("author_id", sha256(pub)); identity.addProperty("public_key", hex(pub));
        identity.addProperty("private_seed", hex(seed)); identity.addProperty("channel_secret", hex(secret));
        identity.addProperty("channel_salt", hex(salt));
        JsonObject channel = new JsonObject(); channel.addProperty("protocol", "NeverMute/channel/v1");
        channel.addProperty("network_id", string(identity, "network_id")); channel.addProperty("author_id", string(identity, "author_id"));
        channel.addProperty("public_key", hex(pub)); channel.addProperty("root_search_key", searchKey(identity, 0));
        channel.addProperty("name", nullToEmpty(name)); channel.addProperty("description", nullToEmpty(description));
        identity.add("channel_config", channel); return identity;
    }

    public static byte[] lookupSalt(JsonObject identity, long index) {
        require(index >= 0, "This client supports nonnegative signed-long search indices");
        byte[] input = concat(DISCOVERY_DOMAIN, fixedHex(string(identity, "network_id"), 32, "network ID"),
                fixedHex(string(identity, "author_id"), 32, "author ID"), ByteBuffer.allocate(8).putLong(index).array());
        try { Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(fixedHex(string(identity, "channel_secret"), 32, "channel secret"), "HmacSHA256")); return mac.doFinal(input); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
    public static String searchKey(JsonObject identity, long index) {
        return hex(digest("SHA-1", concat(fixedHex(string(identity, "public_key"), 32, "public key"), lookupSalt(identity, index))));
    }

    public static byte[] sign(byte[] privateSeed, byte[] message) {
        require(privateSeed.length == 32, "Invalid private seed"); Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, new Ed25519PrivateKeyParameters(privateSeed, 0)); signer.update(message, 0, message.length); return signer.generateSignature();
    }
    public static boolean verify(byte[] publicKey, byte[] message, byte[] signature) {
        if (publicKey.length != 32 || signature.length != 64) return false;
        try { Ed25519Signer verifier = new Ed25519Signer(); verifier.init(false, new Ed25519PublicKeyParameters(publicKey, 0));
            verifier.update(message, 0, message.length); return verifier.verifySignature(signature); }
        catch (RuntimeException ex) { return false; }
    }
    public static JsonObject signedEnvelope(JsonObject payload, JsonObject identity, String domain) {
        JsonObject envelope = new JsonObject(); envelope.add("signed", payload.deepCopy());
        envelope.addProperty("signature", hex(sign(fixedHex(string(identity, "private_seed"), 32, "private seed"), concat(utf8(domain + "\0"), canonicalBytes(payload)))));
        return envelope;
    }

    public static JsonObject preparePackage(File output, JsonObject network, JsonObject identity, long index,
            String title, String shortSummary, String longSummary, String markdown, JsonArray previous, List<File> attachments) throws Exception {
        return preparePackage(output, network, identity, index, title, shortSummary, longSummary, markdown, previous, attachments, Collections.emptyMap());
    }

    public static JsonObject preparePackage(File output, JsonObject network, JsonObject identity, long index,
            String title, String shortSummary, String longSummary, String markdown, JsonArray previous, List<File> attachments,
            Map<String, byte[]> imageVariants) throws Exception {
        validateNetwork(network); require(index >= 0 && index < Long.MAX_VALUE, "Unsupported post index");
        require(networkId(network).equals(string(identity, "network_id")), "Identity belongs to another network");
        byte[] pub = fixedHex(string(identity, "public_key"), 32, "public key");
        require(sha256(pub).equals(string(identity, "author_id")), "Author ID mismatch");
        require(output.list() == null || output.list().length == 0, "Output directory must be empty; retry the existing signed package instead");
        require(output.isDirectory() || output.mkdirs(), "Cannot create output directory");
        File configDir = new File(output, "config"), previewDir = new File(output, "preview"), contentDir = new File(output, "content");
        require(configDir.mkdirs() && previewDir.mkdirs() && contentDir.mkdirs(), "Cannot create publication directories");
        writeJson(new File(configDir, "network.json"), network);
        JsonObject channel = object(identity, "channel_config").deepCopy();
        require(string(channel, "root_search_key").equals(searchKey(identity, 0)), "Channel root mismatch");
        writeJson(new File(configDir, "channel.json"), channel);
        JsonObject links = new JsonObject(); links.addProperty("protocol", "NeverMute/links/v1");
        JsonObject root = new JsonObject(); root.addProperty("index", "0"); root.addProperty("search_key", searchKey(identity, 0)); links.add("root", root);
        JsonArray past = previous == null ? new JsonArray() : previous.deepCopy();
        require(index != 0 || past.isEmpty(), "Root cannot have previous posts"); validatePrevious(past, BigInteger.valueOf(index)); links.add("previous", past);
        writeJson(new File(configDir, "links.json"), links);
        if (attachments != null) for (int i = 0; i < attachments.size(); i++) {
            File source = attachments.get(i); require(source != null && source.exists(), "Attachment is unavailable");
            File destination = new File(contentDir, "files/" + String.format(Locale.ROOT, "%04d-", i + 1) + safeName(source.getName()));
            copyPayload(source, destination);
        }
        JsonObject previewLimits = object(network, "preview");
        title = nullToEmpty(title); shortSummary = nullToEmpty(shortSummary); longSummary = nullToEmpty(longSummary); markdown = nullToEmpty(markdown);
        checkCodepoints(title, number(previewLimits, "title_codepoints"), "Title");
        checkCodepoints(shortSummary, number(previewLimits, "short_codepoints"), "Short preview");
        checkCodepoints(longSummary, number(previewLimits, "long_codepoints"), "Long preview");
        JsonObject preview = new JsonObject(); preview.addProperty("protocol", "NeverMute/preview/v1");
        preview.addProperty("title", title); preview.addProperty("short_preview", shortSummary); preview.addProperty("long_preview", longSummary);
        JsonObject images = new JsonObject();
        if (imageVariants != null && !imageVariants.isEmpty()) {
            for (String size : Arrays.asList("small", "medium", "large")) {
                String filename = null;
                for (String candidate : imageVariants.keySet()) if (candidate.matches(size + "\\.(webp|jpg|jpeg|png)")) {
                    require(filename == null, "Duplicate image variant"); filename = candidate;
                }
                require(filename != null, "All three preview image variants are required");
                Files.write(new File(previewDir, filename).toPath(), imageVariants.get(filename)); images.addProperty(size, filename);
            }
            require(imageVariants.size() == 3, "Unexpected image files");
        }
        preview.add("images", images);
        JsonObject article = new JsonObject(); article.addProperty("path", "text.md");
        byte[] text = utf8(markdown); int textLimit = (int)number(previewLimits, "text_bytes");
        if (text.length > textLimit) {
            File fullText = new File(contentDir, "article.md"); Files.write(fullText.toPath(), text);
            article.addProperty("representation", "excerpt"); article.add("full_text", descriptor(output, fullText));
            text = utf8(truncateUtf8(markdown, textLimit));
        } else article.addProperty("representation", "full");
        preview.add("article", article); Files.write(new File(previewDir, "text.md").toPath(), text);
        writeJson(new File(previewDir, "preview.json"), preview);
        require(new File(previewDir, "preview.json").length() <= number(previewLimits, "description_bytes"), "Preview description exceeds its limit");
        validatePreview(output, network, preview);
        JsonObject contentIndex = new JsonObject(); contentIndex.addProperty("protocol", "NeverMute/content-index/v1");
        JsonArray contentFiles = descriptors(output, contentDir); contentIndex.add("files", contentFiles);
        File indexFile = new File(contentDir, "index.json"); writeJson(indexFile, contentIndex);
        JsonObject indexDescriptor = descriptor(output, indexFile);
        JsonObject post = publicIdentity(identity, index); post.addProperty("protocol", "NeverMute/post/v1");
        post.addProperty("kind", index == 0 ? "root" : "post"); post.addProperty("lookup_salt", hex(lookupSalt(identity, index)));
        post.addProperty("next_search_key", searchKey(identity, index + 1));
        post.addProperty("channel_config_hash", sha256File(new File(configDir, "channel.json")));
        post.add("config_files", descriptors(output, configDir)); post.add("preview_files", descriptors(output, previewDir));
        post.add("content_index", indexDescriptor.deepCopy());
        writeJson(new File(configDir, "post.json"), signedEnvelope(post, identity, "NeverMute/post/v1"));
        JsonObject manifest = publicIdentity(identity, index); manifest.addProperty("protocol", "NeverMute/package/v1");
        manifest.addProperty("channel_config_hash", string(post, "channel_config_hash"));
        JsonArray packageFiles = descriptors(output, configDir); for (JsonElement item : descriptors(output, previewDir)) packageFiles.add(item);
        sortDescriptors(packageFiles); manifest.add("files", packageFiles); manifest.add("content_index", indexDescriptor.deepCopy());
        writeJson(new File(output, "README.json"), signedEnvelope(manifest, identity, "NeverMute/package/v1"));
        return verifyPackage(output, true);
    }

    private static JsonObject publicIdentity(JsonObject identity, long index) {
        JsonObject o = new JsonObject(); for (String key : Arrays.asList("network_id", "author_id", "public_key")) o.addProperty(key, string(identity, key));
        o.addProperty("index", Long.toString(index)); o.addProperty("search_key", searchKey(identity, index)); return o;
    }

    public static JsonObject verifyPackage(File directory, boolean verifyContent) throws Exception {
        require(directory.isDirectory() && !Files.isSymbolicLink(directory.toPath()), "Package directory is unavailable");
        File config = new File(directory, "config"), previewDir = new File(directory, "preview");
        JsonObject network = readCanonical(new File(config, "network.json"), LOCAL_METADATA_CAP); validateNetwork(network);
        JsonObject limits = object(network, "limits");
        serviceDirectorySize(config, number(limits, "config_bytes"), 4);
        serviceDirectorySize(previewDir, number(limits, "preview_bytes"), 5);
        JsonObject envelope = readCanonical(new File(config, "post.json"), (int)number(limits, "config_bytes"));
        JsonObject post = verifyEnvelope(envelope, "NeverMute/post/v1");
        exactKeys(post, set("protocol", "network_id", "author_id", "public_key", "index", "kind", "search_key", "lookup_salt", "next_search_key", "channel_config_hash", "config_files", "preview_files", "content_index"), set("created_at", "extensions"));
        require("NeverMute/post/v1".equals(string(post, "protocol")), "Wrong post protocol");
        String n = networkId(network); require(n.equals(string(post, "network_id")), "Network hash mismatch");
        byte[] pub = fixedHex(string(post, "public_key"), 32, "public key");
        require(sha256(pub).equals(string(post, "author_id")), "Author ID mismatch");
        fixedHex(string(post, "next_search_key"), 20, "next search key");
        byte[] salt = fixedHex(string(post, "lookup_salt"), 32, "lookup salt");
        require(hex(digest("SHA-1", concat(pub, salt))).equals(string(post, "search_key")), "Search key mismatch");
        BigInteger index = decimal(string(post, "index"));
        require(index.compareTo(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.valueOf(2))) <= 0, "Invalid post index");
        require((index.signum() == 0 && "root".equals(string(post, "kind"))) || (index.signum() > 0 && "post".equals(string(post, "kind"))), "Post kind/index mismatch");
        requireDescriptorPaths(post.getAsJsonArray("config_files"), set("config/network.json", "config/channel.json", "config/links.json"));
        verifyDescriptors(directory, post.getAsJsonArray("config_files"), "config/", true);
        JsonObject channel = readCanonical(new File(config, "channel.json"), (int)number(limits, "config_bytes"));
        exactKeys(channel, set("protocol", "network_id", "author_id", "public_key", "root_search_key"), set("name", "description", "extended_profile", "extensions"));
        if (channel.has("name")) string(channel, "name");
        if (channel.has("description")) string(channel, "description");
        require("NeverMute/channel/v1".equals(string(channel, "protocol")), "Wrong channel protocol");
        for (String key : Arrays.asList("network_id", "author_id", "public_key")) require(string(post, key).equals(string(channel, key)), "Channel identity mismatch");
        String channelHash = sha256File(new File(config, "channel.json"));
        require(channelHash.equals(string(post, "channel_config_hash")), "Channel config hash mismatch");
        fixedHex(string(channel, "root_search_key"), 20, "root search key");
        if (index.signum() == 0) require(string(post, "search_key").equals(string(channel, "root_search_key")), "Root address mismatch");
        JsonObject links = readCanonical(new File(config, "links.json"), (int)number(limits, "config_bytes"));
        exactKeys(links, set("protocol", "root", "previous"), set("extended_history", "extensions"));
        require("NeverMute/links/v1".equals(string(links, "protocol")), "Wrong links protocol");
        exactKeys(object(links, "root"), set("index", "search_key"), Collections.emptySet());
        require("0".equals(string(object(links, "root"), "index")) && string(channel, "root_search_key").equals(string(object(links, "root"), "search_key")), "Invalid root link");
        validatePrevious(array(links, "previous"), index);
        if (index.signum() == 0) require(array(links, "previous").isEmpty(), "Root cannot have previous posts");
        requireActualPaths(directory, config, set("config/network.json", "config/channel.json", "config/post.json", "config/links.json"));
        JsonArray previewFiles = array(post, "preview_files"); verifyDescriptors(directory, previewFiles, "preview/", true);
        requireActualPaths(directory, previewDir, descriptorPaths(previewFiles));
        JsonObject preview = readCanonical(new File(previewDir, "preview.json"), (int)number(object(network, "preview"), "description_bytes"));
        validatePreview(directory, network, preview);
        JsonObject contentIndexDescriptor = object(post, "content_index"); validateDescriptor(contentIndexDescriptor, "content/");
        require("content/index.json".equals(string(contentIndexDescriptor, "path")), "Invalid content index path");
        File readmeFile = new File(directory, "README.json");
        if (verifyContent || readmeFile.exists()) {
            JsonObject manifest = verifyEnvelope(readCanonical(readmeFile, (int)number(limits, "readme_bytes")), "NeverMute/package/v1");
            exactKeys(manifest, set("protocol", "network_id", "author_id", "public_key", "index", "search_key", "channel_config_hash", "files", "content_index"), Collections.emptySet());
            require("NeverMute/package/v1".equals(string(manifest, "protocol")), "Wrong package protocol");
            for (String key : Arrays.asList("network_id", "author_id", "public_key", "index", "search_key", "channel_config_hash")) require(string(post, key).equals(string(manifest, key)), "Package identity mismatch");
            require(canonical(contentIndexDescriptor).equals(canonical(object(manifest, "content_index"))), "Content index descriptors disagree");
            JsonArray expected = array(post, "config_files").deepCopy(); expected.add(descriptor(directory, new File(config, "post.json")));
            for (JsonElement item : previewFiles) expected.add(item.deepCopy()); sortDescriptors(expected);
            JsonArray actual = array(manifest, "files").deepCopy(); sortDescriptors(actual);
            require(canonical(expected).equals(canonical(actual)), "Package file descriptors disagree");
            verifyDescriptors(directory, array(manifest, "files"), null, true);
        }
        if (verifyContent) {
            JsonObject catalogue = verifyContentIndex(directory, contentIndexDescriptor);
            JsonArray files = array(catalogue, "files");
            verifyDescriptors(directory, files, "content/", true);
            Set<String> contentPaths = descriptorPaths(files); contentPaths.add("content/index.json");
            requireActualPaths(directory, new File(directory, "content"), contentPaths);
            Set<String> allPaths = descriptorPaths(array(post, "config_files")); allPaths.add("config/post.json");
            allPaths.addAll(descriptorPaths(previewFiles)); allPaths.addAll(contentPaths); allPaths.add("README.json");
            requireActualPaths(directory, directory, allPaths);
            JsonObject article = object(preview, "article");
            if (article.has("full_text")) {
                JsonObject fullText = object(article, "full_text"); validateDescriptor(fullText, "content/");
                require(containsDescriptor(files, fullText), "Full article is not in content index");
            }
        }
        JsonObject result = post.deepCopy(); result.addProperty("path", directory.getAbsolutePath());
        result.addProperty("title", string(preview, "title")); result.addProperty("short_preview", string(preview, "short_preview"));
        result.addProperty("long_preview", string(preview, "long_preview")); result.addProperty("text", strictUtf8(Files.readAllBytes(new File(previewDir, "text.md").toPath())));
        result.addProperty("verification", verifyContent ? "fully_verified" : "preview_verified");
        result.add("network_config", network); result.add("channel_config", channel); result.add("preview", preview); result.add("links", links);
        return result;
    }

    /** Validate a downloaded catalogue against a descriptor obtained from a verified signed post. */
    public static JsonObject verifyContentIndex(File directory, JsonObject signedDescriptor) throws Exception {
        validateDescriptor(signedDescriptor, "content/");
        require("content/index.json".equals(string(signedDescriptor, "path")), "Invalid content index path");
        verifyDescriptor(directory, signedDescriptor, true);
        JsonObject catalogue = readCanonical(resolve(directory, "content/index.json"), LOCAL_METADATA_CAP);
        exactKeys(catalogue, set("protocol", "files"), Collections.emptySet());
        require("NeverMute/content-index/v1".equals(string(catalogue, "protocol")), "Wrong content index protocol");
        JsonArray files = array(catalogue, "files");
        for (JsonElement item : files) {
            require(item.isJsonObject(), "Invalid content file descriptor"); validateDescriptor(item.getAsJsonObject(), "content/");
        }
        require(!descriptorPaths(files).contains("content/index.json"), "Content index must not hash itself");
        return catalogue;
    }

    public static JsonObject verifyEnvelope(JsonObject envelope, String domain) {
        exactKeys(envelope, set("signed", "signature"), Collections.emptySet()); JsonObject payload = object(envelope, "signed");
        byte[] pub = fixedHex(string(payload, "public_key"), 32, "public key");
        require(verify(pub, concat(utf8(domain + "\0"), canonicalBytes(payload)), fixedHex(string(envelope, "signature"), 64, "signature")), "Invalid digital signature");
        return payload;
    }

    public static JsonObject signLookup(JsonObject identity, JsonObject post, String fullInfohash) {
        fixedHex(fullInfohash, 32, "v2 infohash");
        for (String key : Arrays.asList("network_id", "author_id", "public_key")) require(string(identity, key).equals(string(post, key)), "Lookup identity mismatch");
        JsonObject value = new JsonObject(); value.addProperty("protocol", "NeverMute/lookup/v1");
        for (String key : Arrays.asList("network_id", "author_id", "search_key", "lookup_salt")) value.addProperty(key, string(post, key));
        value.addProperty("post_index", string(post, "index")); value.addProperty("torrent_type", "bittorrent-v2"); value.addProperty("infohash", fullInfohash);
        byte[] salt = fixedHex(string(post, "lookup_salt"), 32, "lookup salt"); byte[] encodedValue = bencode(value);
        require(encodedValue.length <= 1000, "DHT payload exceeds 1000 bytes");
        byte[] message = concat(utf8("4:salt" + salt.length + ":"), salt, utf8("3:seqi1e1:v"), encodedValue);
        JsonObject record = new JsonObject(); record.addProperty("k", string(identity, "public_key"));
        record.addProperty("salt", hex(salt)); record.addProperty("seq", 1);
        record.addProperty("sig", hex(sign(fixedHex(string(identity, "private_seed"), 32, "private seed"), message)));
        record.add("v", value); return record;
    }

    /** Bencoding for NeverMute lookup values: JSON strings map to UTF-8 byte strings. */
    public static byte[] bencode(JsonElement value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); bencodeInto(out, value); return out.toByteArray();
    }
    private static void bencodeInto(ByteArrayOutputStream out, JsonElement value) {
        if (value.isJsonObject()) {
            out.write('d'); List<String> keys = new ArrayList<>(value.getAsJsonObject().keySet()); Collections.sort(keys);
            for (String key : keys) { writeBString(out, utf8(key)); bencodeInto(out, value.getAsJsonObject().get(key)); } out.write('e');
        } else if (value.isJsonArray()) {
            out.write('l'); for (JsonElement item : value.getAsJsonArray()) bencodeInto(out, item); out.write('e');
        } else if (value.getAsJsonPrimitive().isNumber()) {
            writeBytes(out, utf8("i" + new BigDecimal(value.getAsString()).toBigIntegerExact() + "e"));
        } else { require(value.getAsJsonPrimitive().isString(), "Unsupported bencode value"); writeBString(out, utf8(value.getAsString())); }
    }
    private static void writeBString(ByteArrayOutputStream out, byte[] bytes) { writeBytes(out, utf8(bytes.length + ":")); writeBytes(out, bytes); }
    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes) { out.write(bytes, 0, bytes.length); }

    private static void validatePreview(File directory, JsonObject network, JsonObject p) throws Exception {
        exactKeys(p, set("protocol", "title", "short_preview", "long_preview", "images", "article"), Collections.emptySet());
        require("NeverMute/preview/v1".equals(string(p, "protocol")), "Wrong preview protocol");
        JsonObject rules = object(network, "preview");
        checkCodepoints(string(p, "title"), number(rules, "title_codepoints"), "Title");
        checkCodepoints(string(p, "short_preview"), number(rules, "short_codepoints"), "Short preview");
        checkCodepoints(string(p, "long_preview"), number(rules, "long_codepoints"), "Long preview");
        JsonObject images = object(p, "images"); Set<String> expectedPaths = set("preview/preview.json", "preview/text.md");
        if (images.size() > 0) {
            exactKeys(images, set("small", "medium", "large"), Collections.emptySet());
            for (String size : Arrays.asList("small", "medium", "large")) {
                String filename = string(images, size); require(filename.matches(size + "\\.(webp|jpg|jpeg|png)"), "Invalid preview filename");
                File image = resolve(directory, "preview/" + filename); JsonObject limit = object(object(rules, "images"), size);
                require(image.isFile() && image.length() <= number(limit, "max_bytes"), "Preview image exceeds its byte limit");
                ImageInfo info = inspectImage(Files.readAllBytes(image.toPath()));
                require(info.width <= number(limit, "max_width") && info.height <= number(limit, "max_height"), "Preview image exceeds dimensions");
                require(!rules.get("static_images").getAsBoolean() || !info.animated, "Animated preview is not allowed");
                require(arrayContains(rules.getAsJsonArray("formats"), info.format), "Image format is not allowed"); expectedPaths.add("preview/" + filename);
            }
        }
        JsonObject article = object(p, "article"); exactKeys(article, set("path", "representation"), set("full_text"));
        require("text.md".equals(string(article, "path")), "Invalid article path");
        require("full".equals(string(article, "representation")) || "excerpt".equals(string(article, "representation")), "Invalid article representation");
        if ("excerpt".equals(string(article, "representation"))) { require(article.has("full_text"), "Missing full article descriptor"); validateDescriptor(object(article, "full_text"), "content/"); }
        File text = resolve(directory, "preview/text.md"); require(text.isFile() && text.length() <= number(rules, "text_bytes"), "Article preview exceeds its limit"); strictUtf8(Files.readAllBytes(text.toPath()));
        requireActualPaths(directory, new File(directory, "preview"), expectedPaths);
    }

    private static final class ImageInfo { final int width, height; final String format; final boolean animated;
        ImageInfo(int w, int h, String f, boolean a) { require(w > 0 && h > 0, "Invalid image dimensions"); width=w; height=h; format=f; animated=a; } }
    private static ImageInfo inspectImage(byte[] data) {
        if (data.length >= 24 && data[0] == (byte)137 && ascii(data, 1, 3).equals("PNG")) {
            int width = be32(data, 16), height = be32(data, 20); boolean animated = false;
            for (int i = 8; i + 12 <= data.length;) { int len = be32(data, i); require(len >= 0 && len <= data.length - i - 12, "Invalid PNG chunk");
                if (ascii(data, i + 4, 4).equals("acTL")) animated=true; i += len + 12; }
            return new ImageInfo(width, height, "image/png", animated);
        }
        if (data.length >= 4 && (data[0]&255)==255 && (data[1]&255)==216) {
            int i=2;
            while (i+3<data.length) { if((data[i++]&255)!=255) continue; int marker=data[i++]&255;
                while(marker==255 && i<data.length) marker=data[i++]&255;
                if(marker==0xd9 || marker==0xda) break; if(marker==0x01 || marker>=0xd0 && marker<=0xd7) continue;
                require(i+1<data.length, "Invalid JPEG"); int len=((data[i]&255)<<8)|(data[i+1]&255); require(len>=2 && len<=data.length-i, "Invalid JPEG segment");
                if(Arrays.asList(0xc0,0xc1,0xc2,0xc3,0xc5,0xc6,0xc7,0xc9,0xca,0xcb,0xcd,0xce,0xcf).contains(marker)) {
                    require(len>=7,"Invalid JPEG dimensions"); return new ImageInfo(((data[i+5]&255)<<8)|(data[i+6]&255),((data[i+3]&255)<<8)|(data[i+4]&255),"image/jpeg",false); }
                i+=len;
            }
        }
        if(data.length>=30 && ascii(data,0,4).equals("RIFF") && ascii(data,8,4).equals("WEBP")) {
            String type=ascii(data,12,4);
            if(type.equals("VP8X")) return new ImageInfo(1+le24(data,24),1+le24(data,27),"image/webp",(data[20]&2)!=0);
            if(type.equals("VP8 ") && data.length>=30) return new ImageInfo(((data[26]&255)|((data[27]&255)<<8))&0x3fff,((data[28]&255)|((data[29]&255)<<8))&0x3fff,"image/webp",false);
            if(type.equals("VP8L") && data.length>=25 && (data[20]&255)==0x2f) { int bits=(data[21]&255)|((data[22]&255)<<8)|((data[23]&255)<<16)|((data[24]&255)<<24);
                return new ImageInfo(1+(bits&0x3fff),1+((bits>>>14)&0x3fff),"image/webp",false); }
        }
        throw invalid("Unrecognized or malformed preview image");
    }
    private static String ascii(byte[] data,int offset,int length) { return new String(data,offset,length,StandardCharsets.US_ASCII); }
    private static int be32(byte[] data,int at) { return ByteBuffer.wrap(data,at,4).getInt(); }
    private static int le24(byte[] d,int i) { return (d[i]&255)|((d[i+1]&255)<<8)|((d[i+2]&255)<<16); }

    private static void validatePrevious(JsonArray previous, BigInteger index) {
        Set<String> seen = new HashSet<>(); for (JsonElement entry : previous) {
            require(entry.isJsonObject(), "Invalid history reference"); JsonObject ref=entry.getAsJsonObject(); exactKeys(ref,set("index","search_key"),Collections.emptySet());
            String text=string(ref,"index"); require(decimal(text).compareTo(index)<0,"History index must precede this post");
            require(seen.add(text),"Duplicate history index"); fixedHex(string(ref,"search_key"),20,"history search key");
        }
    }

    public static JsonObject descriptor(File root, File file) throws Exception {
        require(file.isFile() && !Files.isSymbolicLink(file.toPath()), "Expected a regular file");
        String path=root.getCanonicalFile().toPath().relativize(file.getCanonicalFile().toPath()).toString().replace(File.separatorChar,'/'); validatePath(path);
        JsonObject o=new JsonObject(); o.addProperty("path",path); o.addProperty("size",Long.toString(file.length())); o.addProperty("sha256",sha256File(file)); return o;
    }
    private static JsonArray descriptors(File root,File dir) throws Exception {
        JsonArray a=new JsonArray(); for(File file:regularFiles(dir))a.add(descriptor(root,file)); sortDescriptors(a); return a;
    }
    private static void sortDescriptors(JsonArray descriptors) {
        List<JsonElement> list=new ArrayList<>(); for(JsonElement item:descriptors)list.add(item); list.sort(Comparator.comparing(x->string(x.getAsJsonObject(),"path")));
        while(!descriptors.isEmpty())descriptors.remove(descriptors.size()-1); for(JsonElement item:list)descriptors.add(item);
    }
    private static void validateDescriptor(JsonObject d,String prefix) {
        exactKeys(d,set("path","size","sha256"),Collections.emptySet()); String path=string(d,"path"); validatePath(path);
        require(prefix==null || path.startsWith(prefix),"File is outside its designated directory"); decimal(string(d,"size")); fixedHex(string(d,"sha256"),32,"file hash");
    }
    private static void verifyDescriptor(File root,JsonObject d,boolean verifyBytes) throws Exception {
        validateDescriptor(d,null); File file=resolve(root,string(d,"path")); require(file.isFile() && !Files.isSymbolicLink(file.toPath()),"Missing declared file: "+string(d,"path"));
        require(BigInteger.valueOf(file.length()).equals(decimal(string(d,"size"))),"File size mismatch: "+string(d,"path"));
        if(verifyBytes)require(sha256File(file).equals(string(d,"sha256")),"File hash mismatch: "+string(d,"path"));
    }
    private static void verifyDescriptors(File root,JsonArray descriptors,String prefix,boolean verifyBytes) throws Exception {
        Set<String> seen=new HashSet<>(); for(JsonElement item:descriptors){require(item.isJsonObject(),"Invalid file descriptor"); JsonObject d=item.getAsJsonObject();validateDescriptor(d,prefix);
            require(seen.add(string(d,"path")),"Duplicate file path");verifyDescriptor(root,d,verifyBytes);}
    }
    private static Set<String> descriptorPaths(JsonArray descriptors) {
        Set<String> paths=new HashSet<>();for(JsonElement item:descriptors){JsonObject d=item.getAsJsonObject();validateDescriptor(d,null);require(paths.add(string(d,"path")),"Duplicate file path");}return paths;
    }
    private static void requireDescriptorPaths(JsonArray descriptors,Set<String> expected){require(descriptorPaths(descriptors).equals(expected),"Unexpected declared file set");}
    private static boolean containsDescriptor(JsonArray list,JsonObject target){for(JsonElement item:list)if(canonical(item).equals(canonical(target)))return true;return false;}
    private static void requireActualPaths(File root,File directory,Set<String> expected)throws Exception{
        Set<String> actual=new HashSet<>();for(File file:regularFiles(directory)){String p=root.getCanonicalFile().toPath().relativize(file.getCanonicalFile().toPath()).toString().replace(File.separatorChar,'/');validatePath(p);actual.add(p);}require(actual.equals(expected),"Package contains missing or undeclared files");
    }

    public static void validatePath(String path) {
        require(path!=null && !path.isEmpty() && !path.startsWith("/") && !path.contains("\\") && path.indexOf('\0')<0,"Unsafe relative file path");
        for(String segment:path.split("/",-1)) require(!segment.isEmpty() && !segment.equals(".") && !segment.equals("..") && !segment.contains(":"),"Unsafe file path segment");
    }
    private static File resolve(File root,String path)throws IOException{
        validatePath(path); File file=new File(root,path);String base=root.getCanonicalPath()+File.separator;require(file.getCanonicalPath().startsWith(base),"Path escapes publication");
        File part=file;while(part!=null && !part.getCanonicalFile().equals(root.getCanonicalFile())){require(!Files.isSymbolicLink(part.toPath()),"Symbolic links are forbidden");part=part.getParentFile();}return file;
    }
    private static List<File> regularFiles(File directory)throws IOException{
        require(directory.isDirectory() && !Files.isSymbolicLink(directory.toPath()),"Expected regular directory");List<File> files=new ArrayList<>();collectFiles(directory,files,0);files.sort(Comparator.comparing(File::getPath));return files;
    }
    private static void collectFiles(File dir,List<File> files,int depth)throws IOException{
        require(depth<=64,"Directory nesting exceeds local limit");File[] children=dir.listFiles();require(children!=null,"Cannot list directory");for(File f:children){require(!Files.isSymbolicLink(f.toPath()),"Symbolic links are forbidden");if(f.isDirectory())collectFiles(f,files,depth+1);else{require(f.isFile(),"Unsupported filesystem entry");files.add(f);}}
    }
    private static long directorySize(File dir)throws IOException{long size=0;for(File f:regularFiles(dir)){require(size<=Long.MAX_VALUE-f.length(),"Directory size overflow");size+=f.length();}return size;}
    private static long serviceDirectorySize(File dir, long limit, int maxFiles) throws IOException {
        require(dir.isDirectory() && !Files.isSymbolicLink(dir.toPath()), "Missing service directory");
        long size = 0; int count = 0;
        try (java.nio.file.DirectoryStream<java.nio.file.Path> stream = Files.newDirectoryStream(dir.toPath())) {
            for (java.nio.file.Path path : stream) {
                require(++count <= maxFiles, "Unexpected service files");
                require(!Files.isSymbolicLink(path) && Files.isRegularFile(path), "Service directories contain only regular files");
                long length = Files.size(path); require(length <= limit - size, "Service directory exceeds its byte limit"); size += length;
            }
        }
        return size;
    }
    private static void copyPayload(File source,File target)throws IOException{
        require(!Files.isSymbolicLink(source.toPath()),"Attachment links are forbidden");
        if(source.isDirectory()){require(target.isDirectory()||target.mkdirs(),"Cannot create attachment directory");File[] children=source.listFiles();require(children!=null,"Attachment directory unavailable");Arrays.sort(children,Comparator.comparing(File::getName));for(File f:children)copyPayload(f,new File(target,safeName(f.getName())));}
        else{require(source.isFile(),"Attachment is not a regular file");File parent=target.getParentFile();require(parent.isDirectory()||parent.mkdirs(),"Cannot create attachment directory");require(!target.exists(),"Attachment path collision");try(InputStream in=new FileInputStream(source);OutputStream out=new FileOutputStream(target)){byte[]buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);}}
    }
    private static String safeName(String name){String clean=name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_");if(clean.isEmpty()||clean.equals(".")||clean.equals(".."))clean="file";return clean;}
    public static String sha256File(File file)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(file)){byte[]b=new byte[65536];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return hex(d.digest());}
    public static JsonObject readCanonical(File file,int limit)throws Exception{
        require(file.isFile() && !Files.isSymbolicLink(file.toPath()) && file.length()<=limit,"Service file missing or exceeds local byte limit: "+file.getName());byte[]bytes=Files.readAllBytes(file.toPath());
        JsonObject value=parseObject(strictUtf8(bytes));require(Arrays.equals(bytes,canonicalBytes(value)),"Service JSON is not canonical: "+file.getName());return value;
    }
    public static void writeJson(File file,JsonObject value)throws IOException{Files.write(file.toPath(),canonicalBytes(value));}
    private static String strictUtf8(byte[] bytes)throws CharacterCodingException{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();}
    private static String truncateUtf8(String text,int max){int bytes=0,end=0;while(end<text.length()){int cp=text.codePointAt(end);int count=cp<=0x7f?1:cp<=0x7ff?2:cp<=0xffff?3:4;if(bytes+count>max)break;bytes+=count;end+=Character.charCount(cp);}return text.substring(0,end);}
    private static void checkCodepoints(String value,long limit,String label){require(value.codePointCount(0,value.length())<=limit,label+" exceeds its character limit");}
    private static BigInteger decimal(String value){require(value.length()<=64,"Decimal value exceeds local parser limit");require(value.matches("0|[1-9][0-9]*"),"Expected canonical nonnegative decimal string");return new BigInteger(value);}
    private static long number(JsonObject o,String key){require(o.has(key)&&o.get(key).isJsonPrimitive()&&o.get(key).getAsJsonPrimitive().isNumber(),"Missing numeric field: "+key);try{return new BigDecimal(o.get(key).getAsString()).longValueExact();}catch(Exception ex){throw invalid("Invalid integer field: "+key);}}
    private static String string(JsonObject o,String key){require(o!=null&&o.has(key)&&o.get(key).isJsonPrimitive()&&o.get(key).getAsJsonPrimitive().isString(),"Missing string field: "+key);return o.get(key).getAsString();}
    private static JsonObject object(JsonObject o,String key){require(o!=null&&o.has(key)&&o.get(key).isJsonObject(),"Missing object field: "+key);return o.getAsJsonObject(key);}
    private static JsonArray array(JsonObject o,String key){require(o!=null&&o.has(key)&&o.get(key).isJsonArray(),"Missing array field: "+key);return o.getAsJsonArray(key);}
    private static boolean arrayContains(JsonArray a,String s){for(JsonElement item:a)if(item.isJsonPrimitive()&&item.getAsJsonPrimitive().isString()&&s.equals(item.getAsString()))return true;return false;}
    private static Set<String> set(String...values){return new HashSet<>(Arrays.asList(values));}
    private static void exactKeys(JsonObject o,Set<String>required,Set<String>optional){require(o.keySet().containsAll(required),"Missing required JSON fields");Set<String>allowed=new HashSet<>(required);allowed.addAll(optional);require(allowed.containsAll(o.keySet()),"Unknown JSON fields");}
    private static byte[] utf8(String value){return value.getBytes(StandardCharsets.UTF_8);}
    private static byte[] digest(String algorithm,byte[]bytes){try{return MessageDigest.getInstance(algorithm).digest(bytes);}catch(Exception ex){throw new IllegalStateException(ex);}}
    private static byte[] concat(byte[]...arrays){int length=0;for(byte[]a:arrays)length+=a.length;byte[]result=new byte[length];int at=0;for(byte[]a:arrays){System.arraycopy(a,0,result,at,a.length);at+=a.length;}return result;}
    private static String nullToEmpty(String value){return value==null?"":value;}
    private static void require(boolean condition,String message){if(!condition)throw invalid(message);}
    private static IllegalArgumentException invalid(String message){return new IllegalArgumentException(message);}
}
