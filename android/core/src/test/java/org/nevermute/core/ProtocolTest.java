package org.nevermute.core;

import com.google.gson.*;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

import static org.junit.Assert.*;

public class ProtocolTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private JsonObject network;
    private JsonObject identity;

    @Before public void initialize() {
        network = Protocol.defaultNetwork();
        JsonObject cost = network.getAsJsonObject("channel_kdf");
        cost.addProperty("memory_kib", 32); cost.addProperty("iterations", 1); cost.addProperty("parallelism", 1);
        identity = Protocol.createIdentity(network, "A channel", "A description", "test password");
    }

    @Test public void canonicalJsonPreservesUnicodeAndSortsUtf16Keys() throws Exception {
        JsonObject object = Protocol.parseObject("{\"z\":2,\"a\":\"x\\n😀\"}");
        assertEquals("{\"a\":\"x\\n😀\",\"z\":2}", Protocol.canonical(object));
        assertThrows(IllegalArgumentException.class, () -> Protocol.parseObject("{\"x\":1,\"x\":2}"));
        assertThrows(IllegalArgumentException.class, () -> Protocol.canonical(new JsonPrimitive(9007199254740992L)));
        assertThrows(IllegalArgumentException.class, () -> Protocol.canonical(new JsonPrimitive(1.5)));
        assertThrows(IllegalArgumentException.class, () -> Protocol.canonical(new JsonPrimitive("\uD800")));
    }

    @Test public void ed25519MatchesRfc8032Vector() {
        byte[] seed = Protocol.unhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
        byte[] pub = Protocol.unhex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
        String expected = "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555f" +
                "b8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b";
        byte[] signature = Protocol.sign(seed, new byte[0]);
        assertEquals(expected, Protocol.hex(signature)); assertTrue(Protocol.verify(pub, new byte[0], signature));
        assertFalse(Protocol.verify(pub, new byte[]{1}, signature));
    }

    @Test public void identityAndRootAreDerivedConsistently() {
        assertEquals(Protocol.networkId(network), identity.get("network_id").getAsString());
        assertEquals(Protocol.sha256(Protocol.unhex(identity.get("public_key").getAsString())), identity.get("author_id").getAsString());
        assertEquals(Protocol.searchKey(identity, 0), identity.getAsJsonObject("channel_config").get("root_search_key").getAsString());
        assertEquals(Protocol.searchKey(identity, 1000000), Protocol.searchKey(identity.deepCopy(), 1000000));
        assertNotEquals(Protocol.searchKey(identity, 0), Protocol.searchKey(identity, 1));
    }

    @Test public void textOnlyRootRoundTripsAndFilesAreAuthenticated() throws Exception {
        File output = temporary.newFolder("root");
        JsonObject result = prepare(output, 0, "Root", "Hello world", Collections.emptyList());
        assertEquals("fully_verified", result.get("verification").getAsString());
        assertEquals("root", result.get("kind").getAsString()); assertEquals("0", result.get("index").getAsString());
        assertEquals("Hello world", result.get("text").getAsString());
        assertEquals("preview_verified", Protocol.verifyPackage(output, false).get("verification").getAsString());
        assertTrue(new File(output, "README.json").length() <= 32768);
        assertTrue(new File(output, "content/index.json").isFile());
    }

    @Test public void attachmentBytesAndDirectoryTreeRoundTrip() throws Exception {
        File folder = temporary.newFolder("attachments"); File sub = new File(folder, "nested"); assertTrue(sub.mkdirs());
        Files.write(new File(sub, "document.txt").toPath(), "Document bytes".getBytes(StandardCharsets.UTF_8));
        File output = temporary.newFolder("with-content"); prepare(output, 1, "Document", "Article", Arrays.asList(folder));
        JsonObject index = Protocol.readCanonical(new File(output, "content/index.json"), Protocol.LOCAL_METADATA_CAP);
        assertEquals(1, index.getAsJsonArray("files").size());
        String path = index.getAsJsonArray("files").get(0).getAsJsonObject().get("path").getAsString();
        assertTrue(path.endsWith("nested/document.txt"));
        Files.write(new File(output, path).toPath(), "Changed bytes".getBytes(StandardCharsets.UTF_8));
        assertEquals("preview_verified", Protocol.verifyPackage(output, false).get("verification").getAsString());
        assertThrows(IllegalArgumentException.class, () -> Protocol.verifyPackage(output, true));
    }

    @Test public void longUnicodeArticleMovesToContentWithoutBrokenUtf8() throws Exception {
        String markdown = "😀З".repeat(9000); File output = temporary.newFolder("long-article");
        JsonObject result = prepare(output, 1, "Long article", markdown, Collections.emptyList());
        assertEquals("excerpt", result.getAsJsonObject("preview").getAsJsonObject("article").get("representation").getAsString());
        assertTrue(new File(output, "preview/text.md").length() <= 40960);
        assertEquals(markdown, Files.readString(new File(output, "content/article.md").toPath()));
        assertFalse(result.get("text").getAsString().contains("\uFFFD"));
    }

    @Test public void changedPreviewFailsEvenWithOriginalSignedPost() throws Exception {
        File output = temporary.newFolder("tampered-preview"); prepare(output, 1, "Original", "Original bytes", Collections.emptyList());
        Files.write(new File(output, "preview/text.md").toPath(), "Forged bytes!!".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> Protocol.verifyPackage(output, false));
    }

    @Test public void forgedSignatureIsRejected() throws Exception {
        File output = temporary.newFolder("tampered-signature"); prepare(output, 1, "Original", "Article", Collections.emptyList());
        File postFile = new File(output, "config/post.json"); JsonObject envelope = Protocol.readCanonical(postFile, 32768);
        envelope.addProperty("signature", "00".repeat(64)); Protocol.writeJson(postFile, envelope);
        assertThrows(IllegalArgumentException.class, () -> Protocol.verifyPackage(output, false));
    }

    @Test public void rootManifestIsUnneededForPreviewButRequiredForFullValidation() throws Exception {
        File output = temporary.newFolder("partial"); prepare(output, 1, "Original", "Article", Collections.emptyList());
        Files.delete(new File(output, "README.json").toPath()); Files.delete(new File(output, "content/index.json").toPath());
        assertEquals("preview_verified", Protocol.verifyPackage(output, false).get("verification").getAsString());
        assertThrows(IllegalArgumentException.class, () -> Protocol.verifyPackage(output, true));
    }

    @Test public void suppliedRootManifestMustBeValidEvenForPreviewOnlyImport() throws Exception {
        File output = temporary.newFolder("bad-supplied-readme"); prepare(output, 1, "Post", "Body", Collections.emptyList());
        File readme = new File(output, "README.json"); JsonObject envelope = Protocol.readCanonical(readme, 32768);
        envelope.addProperty("signature", "00".repeat(64)); Protocol.writeJson(readme, envelope);
        assertThrows(IllegalArgumentException.class, () -> Protocol.verifyPackage(output, false));
        Files.delete(readme.toPath());
        assertEquals("preview_verified", Protocol.verifyPackage(output, false).get("verification").getAsString());
    }

    @Test public void catalogueCanBeAuthenticatedBeforePayloadButTamperingIsRejected() throws Exception {
        File attachment = temporary.newFile("catalogue-payload.txt"); Files.writeString(attachment.toPath(), "Bytes");
        File output = temporary.newFolder("catalogue-only"); JsonObject post = prepare(output, 1, "Post", "Body", Arrays.asList(attachment));
        JsonObject descriptor = post.getAsJsonObject("content_index");
        JsonObject catalogue = Protocol.verifyContentIndex(output, descriptor);
        String payload = catalogue.getAsJsonArray("files").get(0).getAsJsonObject().get("path").getAsString();
        Files.delete(new File(output, payload).toPath());
        assertEquals(1, Protocol.verifyContentIndex(output, descriptor).getAsJsonArray("files").size());
        Files.writeString(new File(output, "content/index.json").toPath(), "{}");
        assertThrows(IllegalArgumentException.class, () -> Protocol.verifyContentIndex(output, descriptor));
    }

    @Test public void packageConstructionIsDeterministicForRetries() throws Exception {
        File first = temporary.newFolder("first"); File second = temporary.newFolder("second");
        prepare(first, 1, "Repeat", "Same body", Collections.emptyList()); prepare(second, 1, "Repeat", "Same body", Collections.emptyList());
        assertArrayEquals(Files.readAllBytes(new File(first, "README.json").toPath()), Files.readAllBytes(new File(second, "README.json").toPath()));
        assertArrayEquals(Files.readAllBytes(new File(first, "config/post.json").toPath()), Files.readAllBytes(new File(second, "config/post.json").toPath()));
        assertThrows(IllegalArgumentException.class, () -> prepare(first, 1, "Other", "Body", Collections.emptyList()));
    }

    @Test public void unsafePathsAndExtraFilesAreRejected() throws Exception {
        for (String path : Arrays.asList("../secret", "/absolute", "content/../outside", "content\\bad", "content//file", "content/C:disk"))
            assertThrows(IllegalArgumentException.class, () -> Protocol.validatePath(path));
        File output = temporary.newFolder("extra-file"); prepare(output, 1, "Post", "Body", Collections.emptyList());
        Files.write(new File(output, "content/unlisted.txt").toPath(), new byte[]{1});
        assertThrows(IllegalArgumentException.class, () -> Protocol.verifyPackage(output, true));
    }

    @Test public void sizeAndCharacterLimitsAreEnforced() throws Exception {
        File output = temporary.newFolder("title-limit");
        assertThrows(IllegalArgumentException.class, () -> prepare(output, 1, "X".repeat(161), "Body", Collections.emptyList()));
        JsonObject small = network.deepCopy(); small.getAsJsonObject("limits").addProperty("readme_bytes", 100);
        JsonObject smallIdentity = Protocol.createIdentity(small, "Name", "", "password"); File capped = temporary.newFolder("small-readme");
        assertThrows(IllegalArgumentException.class, () -> Protocol.preparePackage(capped, small, smallIdentity, 0, "Title", "", "", "", new JsonArray(), Collections.emptyList()));
    }

    @Test public void staticPngVariantsAreValidatedAndMissingVariantIsRejected() throws Exception {
        byte[] png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aOMcAAAAASUVORK5CYII=");
        Map<String, byte[]> images = new HashMap<>(); images.put("small.png", png); images.put("medium.png", png); images.put("large.png", png);
        File output = temporary.newFolder("images"); JsonObject result = Protocol.preparePackage(output, network, identity, 1, "Images", "", "", "", new JsonArray(), Collections.emptyList(), images);
        assertEquals(3, result.getAsJsonObject("preview").getAsJsonObject("images").size());
        images.remove("large.png"); File invalid = temporary.newFolder("missing-image");
        assertThrows(IllegalArgumentException.class, () -> Protocol.preparePackage(invalid, network, identity, 1, "Images", "", "", "", new JsonArray(), Collections.emptyList(), images));
    }

    @Test public void lookupRecordHasVerifiableBep44Signature() throws Exception {
        File output = temporary.newFolder("lookup"); JsonObject post = prepare(output, 1, "Post", "Body", Collections.emptyList());
        JsonObject record = Protocol.signLookup(identity, post, "ab".repeat(32)); byte[] salt = Protocol.unhex(record.get("salt").getAsString());
        byte[] prefix = ("4:salt" + salt.length + ":").getBytes(StandardCharsets.UTF_8);
        byte[] middle = "3:seqi1e1:v".getBytes(StandardCharsets.UTF_8); byte[] value = Protocol.bencode(record.get("v"));
        byte[] message = new byte[prefix.length + salt.length + middle.length + value.length]; int pos = 0;
        for (byte[] part : Arrays.asList(prefix, salt, middle, value)) { System.arraycopy(part, 0, message, pos, part.length); pos += part.length; }
        assertTrue(value.length <= 1000);
        assertTrue(Protocol.verify(Protocol.unhex(record.get("k").getAsString()), message, Protocol.unhex(record.get("sig").getAsString())));
        message[message.length - 1] ^= 1;
        assertFalse(Protocol.verify(Protocol.unhex(record.get("k").getAsString()), message, Protocol.unhex(record.get("sig").getAsString())));
    }

    private JsonObject prepare(File output, long index, String title, String text, List<File> attachments) throws Exception {
        return Protocol.preparePackage(output, network, identity, index, title, "Short", "Long", text, new JsonArray(), attachments);
    }
}
