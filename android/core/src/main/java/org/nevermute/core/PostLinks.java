package org.nevermute.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Public post addresses. A magnet's identity hint is checked against the signed package after retrieval. */
public final class PostLinks {
    private PostLinks() {}
    private static final Pattern ADDRESS = Pattern.compile("([0-9a-f]{64})\\.([0-9a-f]{64})\\.([0-9a-f]{40})", Pattern.CASE_INSENSITIVE);
    private static final Pattern V2_TOPIC = Pattern.compile("urn:btmh:1220([0-9a-f]{64})", Pattern.CASE_INSENSITIVE);

    public static String neverMute(JsonObject post) {
        return "nevermute://" + address(post);
    }

    /** Lowercase spelling retained for UI callers. */
    public static String nevermute(JsonObject post) { return neverMute(post); }

    /** Returns null until an actual full BitTorrent v2 infohash is available. */
    public static String magnet(JsonObject post) {
        String hash = text(post, "infohash");
        if (!hash.matches("[0-9a-fA-F]{64}")) return null;
        String title = text(post, "title");
        return "magnet:?xt=urn:btmh:1220" + hash.toLowerCase(Locale.ROOT)
                + (title.isEmpty() ? "" : "&dn=" + encode(title)) + "&x.nm=" + address(post);
    }

    public static String shareText(JsonObject post) {
        String logical = neverMute(post), direct = magnet(post);
        return direct == null ? logical : logical + "\n" + direct;
    }

    public static final class Parsed {
        public final String networkId, authorId, searchKey, infohash, title;
        private final boolean magnet;
        private Parsed(String networkId, String authorId, String searchKey, String infohash, String title, boolean magnet) {
            this.networkId = networkId; this.authorId = authorId; this.searchKey = searchKey;
            this.infohash = infohash; this.title = title; this.magnet = magnet;
        }
        public boolean hasIdentity() { return !networkId.isEmpty(); }
        public boolean isMagnet() { return magnet; }
    }

    /** Parses one URL/address, never text containing an embedded URL. Values are decoded only after splitting parameters. */
    public static Parsed parse(String input) {
        if (input == null) throw new IllegalArgumentException("Enter a NeverMute address or a BitTorrent v2 magnet link.");
        String link = input.trim();
        if (link.regionMatches(true, 0, "magnet:", 0, 7)) return parseMagnet(link);
        if (link.regionMatches(true, 0, "nevermute://", 0, 12)) link = link.substring(12);
        if (link.startsWith("post/")) link = link.substring(5);
        String[] identity = identity(link);
        return new Parsed(identity[0], identity[1], identity[2], null, "", false);
    }

    /** Enforces optional discovery hints before importing a separately authenticated package. */
    public static void requireIdentity(JsonObject verified, String networkId, String authorId, String searchKey) {
        if (networkId != null && !networkId.isEmpty() && !networkId.equals(text(verified, "network_id")))
            throw new IllegalArgumentException("Downloaded package belongs to another network.");
        if (authorId != null && !authorId.isEmpty() && !authorId.equals(text(verified, "author_id")))
            throw new IllegalArgumentException("Downloaded package belongs to another author.");
        if (searchKey != null && !searchKey.isEmpty() && !searchKey.equals(text(verified, "search_key")))
            throw new IllegalArgumentException("Downloaded package has a different search key.");
    }

    private static Parsed parseMagnet(String link) {
        final URI uri;
        try { uri = new URI(link); }
        catch (URISyntaxException ex) { throw new IllegalArgumentException("Malformed magnet link or percent encoding.", ex); }
        String raw = uri.getRawSchemeSpecificPart();
        if (!"magnet".equalsIgnoreCase(uri.getScheme()) || raw == null || !raw.startsWith("?") || uri.getRawFragment() != null)
            throw new IllegalArgumentException("Use a magnet link with a query and no fragment.");
        String topic = null, hint = null, title = ""; boolean haveTitle = false;
        for (String parameter : raw.substring(1).split("&", -1)) {
            int equals = parameter.indexOf('=');
            String name = decode(equals < 0 ? parameter : parameter.substring(0, equals)).toLowerCase(Locale.ROOT);
            String value = decode(equals < 0 ? "" : parameter.substring(equals + 1));
            if ("xt".equals(name)) {
                String next = value.toLowerCase(Locale.ROOT);
                if (topic != null && !topic.equals(next)) throw new IllegalArgumentException("Magnet link contains conflicting exact topics (xt).");
                topic = next;
            } else if ("x.nm".equals(name)) {
                String[] parts = identity(value);
                String next = String.join(".", parts);
                if (hint != null && !hint.equals(next)) throw new IllegalArgumentException("Magnet link contains conflicting NeverMute addresses (x.nm).");
                hint = next;
            } else if ("dn".equals(name) && !haveTitle) { title = value; haveTitle = true; }
        }
        if (topic != null && topic.startsWith("urn:btih:"))
            throw new IllegalArgumentException("BitTorrent v1 magnets are unsupported. Use a BitTorrent v2 btmh SHA-256 magnet link.");
        Matcher hash = V2_TOPIC.matcher(topic == null ? "" : topic);
        if (!hash.matches()) throw new IllegalArgumentException("Use a BitTorrent v2 magnet link containing a full btmh SHA-256 hash.");
        String[] parts = hint == null ? new String[]{"", "", ""} : identity(hint);
        return new Parsed(parts[0], parts[1], parts[2], hash.group(1), title, true);
    }

    private static String address(JsonObject post) {
        String value = text(post, "network_id") + "." + text(post, "author_id") + "." + text(post, "search_key");
        return String.join(".", identity(value));
    }

    private static String[] identity(String address) {
        Matcher matcher = ADDRESS.matcher(address);
        if (!matcher.matches()) throw new IllegalArgumentException("Enter an exact NetworkID.AuthorID.SearchKey address (64.64.40 hexadecimal characters).");
        return new String[]{matcher.group(1).toLowerCase(Locale.ROOT), matcher.group(2).toLowerCase(Locale.ROOT), matcher.group(3).toLowerCase(Locale.ROOT)};
    }

    private static String text(JsonObject object, String key) {
        if (object == null) return "";
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private static String encode(String value) {
        try {
            // Validate UTF-16 before URLEncoder, which otherwise silently replaces unpaired surrogates.
            StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(value));
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (Exception ex) { throw new IllegalArgumentException("Link text is not valid Unicode.", ex); }
    }

    private static String decode(String value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < value.length();) {
            char c = value.charAt(i);
            if (c == '%') {
                if (i + 2 >= value.length()) throw new IllegalArgumentException("Malformed percent encoding in magnet link.");
                int a = Character.digit(value.charAt(i + 1), 16), b = Character.digit(value.charAt(i + 2), 16);
                if (a < 0 || b < 0) throw new IllegalArgumentException("Malformed percent encoding in magnet link.");
                bytes.write((a << 4) | b); i += 3;
            } else if (c == '+') { bytes.write(' '); i++; }
            else {
                int end = i + 1;
                if (Character.isHighSurrogate(c)) {
                    if (end >= value.length() || !Character.isLowSurrogate(value.charAt(end))) throw new IllegalArgumentException("Invalid Unicode in magnet link.");
                    end++;
                } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("Invalid Unicode in magnet link.");
                byte[] literal = value.substring(i, end).getBytes(StandardCharsets.UTF_8);
                bytes.write(literal, 0, literal.length); i = end;
            }
        }
        try {
            String result = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            if (result.indexOf('\0') >= 0) throw new IllegalArgumentException("NUL is not allowed in magnet links.");
            return result;
        } catch (CharacterCodingException ex) { throw new IllegalArgumentException("Magnet link contains invalid UTF-8.", ex); }
    }
}
