package org.nevermute.core;

import com.google.gson.JsonObject;
import org.junit.Test;
import java.util.Locale;
import static org.junit.Assert.*;

public class PostLinksTest {
    private static final String NETWORK = repeat('a', 64), AUTHOR = repeat('b', 64), SEARCH = repeat('c', 40);
    private static final String HASH = repeat('d', 64), OTHER_HASH = repeat('e', 64);
    private static final String ADDRESS = NETWORK + "." + AUTHOR + "." + SEARCH;
    private static final String MAGNET = "magnet:?xt=urn:btmh:1220" + HASH;

    @Test public void logicalAddressRoundTripsAndNormalizesHex() {
        JsonObject post = post();
        assertEquals("nevermute://" + ADDRESS, PostLinks.neverMute(post));
        assertEquals(PostLinks.neverMute(post), PostLinks.nevermute(post));
        for (String link : new String[]{ADDRESS, "nevermute://" + ADDRESS, "nevermute://post/" + ADDRESS,
                "post/" + ADDRESS, " NEVERMUTE://" + ADDRESS.toUpperCase(Locale.ROOT) + " "}) {
            PostLinks.Parsed parsed = PostLinks.parse(link);
            assertTrue(parsed.hasIdentity()); assertFalse(parsed.isMagnet());
            assertEquals(NETWORK, parsed.networkId); assertEquals(AUTHOR, parsed.authorId); assertEquals(SEARCH, parsed.searchKey);
            assertNull(parsed.infohash);
        }
    }

    @Test public void generatedMagnetPreservesUnicodeAndQueryCharactersInTitle() {
        JsonObject post = post();
        String title = "Новость и DeX 😀 &xt=evil + #? = / 100%";
        post.addProperty("title", title); post.addProperty("infohash", HASH.toUpperCase(Locale.ROOT));
        String magnet = PostLinks.magnet(post);
        assertTrue(magnet.startsWith(MAGNET + "&dn=")); assertTrue(magnet.endsWith("&x.nm=" + ADDRESS));
        assertTrue(magnet.contains("%20")); assertTrue(magnet.contains("%26"));
        assertTrue(magnet.contains("%2B")); assertTrue(magnet.contains("%23")); assertFalse(magnet.contains(" "));
        PostLinks.Parsed parsed = PostLinks.parse(magnet);
        assertTrue(parsed.isMagnet()); assertTrue(parsed.hasIdentity()); assertEquals(HASH, parsed.infohash);
        assertEquals(title, parsed.title); assertEquals(SEARCH, parsed.searchKey);
        assertEquals(PostLinks.neverMute(post) + "\n" + magnet, PostLinks.shareText(post));
    }

    @Test public void rawV2MagnetWithoutIdentityRemainsSupported() {
        PostLinks.Parsed parsed = PostLinks.parse(MAGNET + "&tr=https%3A%2F%2Fexample.com%2Fannounce&dn=A+title");
        assertTrue(parsed.isMagnet()); assertFalse(parsed.hasIdentity()); assertEquals(HASH, parsed.infohash);
        assertEquals("", parsed.networkId); assertEquals("", parsed.authorId); assertEquals("", parsed.searchKey);
        assertEquals("A title", parsed.title);
    }

    @Test public void absentOrInvalidHashNeverProducesAMagnet() {
        JsonObject post = post();
        assertNull(PostLinks.magnet(post)); assertEquals(PostLinks.neverMute(post), PostLinks.shareText(post));
        for (String hash : new String[]{"", repeat('a', 40), repeat('g', 64), "1220" + HASH, HASH + "&xt=bad"}) {
            post.addProperty("infohash", hash); assertNull(PostLinks.magnet(post));
        }
    }

    @Test public void encodedTitleCannotInjectAnExactTopicOrIdentityHint() {
        String dn = "safe%26xt%3Durn%3Abtmh%3A1220" + OTHER_HASH + "%26x.nm%3Dbad";
        PostLinks.Parsed parsed = PostLinks.parse(MAGNET + "&dn=" + dn + "&x.nm=" + ADDRESS);
        assertEquals(HASH, parsed.infohash); assertEquals(SEARCH, parsed.searchKey);
        assertTrue(parsed.title.contains("&xt=urn:btmh:1220" + OTHER_HASH));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse("magnet:?dn=" + dn));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse("magnet:?xt=urn%253Abtmh%253A1220" + HASH));
    }

    @Test public void conflictingDuplicateTopicsAndHintsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse(MAGNET + "&xt=urn:btmh:1220" + OTHER_HASH));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse(MAGNET + "&%78t=urn:btmh:1220" + OTHER_HASH));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse(MAGNET + "&x.nm=" + ADDRESS + "&x.nm=" + NETWORK + "." + AUTHOR + "." + repeat('f', 40)));
        PostLinks.Parsed same = PostLinks.parse(MAGNET + "&xt=URN:BTMH:1220" + HASH.toUpperCase(Locale.ROOT)
                + "&x.nm=" + ADDRESS + "&X.NM=" + ADDRESS.toUpperCase(Locale.ROOT));
        assertEquals(HASH, same.infohash); assertEquals(SEARCH, same.searchKey);
    }

    @Test public void malformedEscapesAndInvalidUtf8AreRejected() {
        for (String suffix : new String[]{"%", "%0", "%GG", "%FF", "%C3%28", "%ED%A0%80", "%00"})
            assertThrows(suffix, IllegalArgumentException.class, () -> PostLinks.parse(MAGNET + "&dn=" + suffix));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse(MAGNET + "&dn=space title"));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse(MAGNET + "#xt=urn:btmh:1220" + OTHER_HASH));
        JsonObject post = post(); post.addProperty("infohash", HASH); post.addProperty("title", "bad\uD800");
        assertThrows(IllegalArgumentException.class, () -> PostLinks.magnet(post));
    }

    @Test public void v1AndIncompleteV2HaveClearErrors() {
        IllegalArgumentException v1 = assertThrows(IllegalArgumentException.class,
                () -> PostLinks.parse("magnet:?xt=urn:btih:" + repeat('a', 40)));
        assertTrue(v1.getMessage().contains("v1")); assertTrue(v1.getMessage().contains("unsupported"));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse("magnet:?xt=urn:btmh:1220" + repeat('a', 40)));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse("magnet:?xt=urn:btmh:1221" + HASH));
    }

    @Test public void identityHintsMustBeExactCompleteAddresses() {
        for (String address : new String[]{NETWORK + "." + AUTHOR, ADDRESS + ".extra", NETWORK + "." + AUTHOR + "." + repeat('c', 39),
                NETWORK + "." + AUTHOR + "." + repeat('z', 40), "nevermute://" + ADDRESS})
            assertThrows(address, IllegalArgumentException.class, () -> PostLinks.parse(MAGNET + "&x.nm=" + address));
        PostLinks.Parsed encoded = PostLinks.parse(MAGNET + "&x.nm=" + ADDRESS.replace(".", "%2E"));
        assertEquals(SEARCH, encoded.searchKey);
        JsonObject invalid = post(); invalid.remove("search_key"); invalid.addProperty("infohash", HASH);
        assertThrows(IllegalArgumentException.class, () -> PostLinks.neverMute(invalid));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.magnet(invalid));
    }

    @Test public void authenticatedPackageMustMatchEveryProvidedHintBeforeImport() {
        JsonObject verified = post();
        PostLinks.requireIdentity(verified, NETWORK, AUTHOR, SEARCH);
        PostLinks.requireIdentity(verified, "", "", null); // raw magnet relies on the authenticated package's own identity
        assertThrows(IllegalArgumentException.class, () -> PostLinks.requireIdentity(verified, repeat('f', 64), AUTHOR, SEARCH));
        assertThrows(IllegalArgumentException.class, () -> PostLinks.requireIdentity(verified, NETWORK, repeat('f', 64), SEARCH));
        // Same channel, different post: checking only NetworkID and AuthorID would accept the wrong publication.
        assertThrows(IllegalArgumentException.class, () -> PostLinks.requireIdentity(verified, NETWORK, AUTHOR, repeat('f', 40)));
    }

    @Test public void combinedShareTextIsNotMistakenForASingleAddress() {
        JsonObject post = post(); post.addProperty("infohash", HASH);
        assertThrows(IllegalArgumentException.class, () -> PostLinks.parse(PostLinks.shareText(post)));
    }

    private static JsonObject post() {
        JsonObject post = new JsonObject(); post.addProperty("network_id", NETWORK); post.addProperty("author_id", AUTHOR);
        post.addProperty("search_key", SEARCH); post.addProperty("title", "A post"); return post;
    }
    private static String repeat(char c, int count) { char[] chars = new char[count]; java.util.Arrays.fill(chars, c); return new String(chars); }
}
