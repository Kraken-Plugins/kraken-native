package com.kraken.client.mapping;

import com.kraken.api.ClientBuild;
import com.kraken.api.mapping.Mapping;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Downloads, checks and caches published mappings from a store on a loopback server, signed with a key made for the
 * test.
 */
class RemoteMappingsTest {
    private static final String VERSION = "243.9";
    private static final String SHA256 = "ab".repeat(32);
    private static final ClientBuild BUILD = new ClientBuild(VERSION, SHA256);

    @TempDir
    Path cache;

    private FakeMappingStore store;
    private final List<LogRecord> warnings = new CopyOnWriteArrayList<>();
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord record) {
            if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                warnings.add(record);
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void setUp() throws IOException, GeneralSecurityException {
        store = new FakeMappingStore();
        Logger.getLogger("kraken").addHandler(handler);
    }

    @AfterEach
    void tearDown() {
        Logger.getLogger("kraken").removeHandler(handler);
        store.close();
    }

    @Test
    void returnsAndCachesASignedMapping() throws Exception {
        byte[] json = FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT);
        store.publish(SHA256, json);
        RemoteMappings remote = store.remote(cache);

        Optional<Mapping> found = remote.find(BUILD);

        assertTrue(found.isPresent(), "the published mapping");
        assertEquals(VERSION, found.get().version());
        assertEquals(SHA256, found.get().sha256());
        assertEquals(0xeb1030L, found.get().global("client"));
        Path file = remote.cacheFile(BUILD);
        assertEquals(cache.resolve("v" + Mapping.FORMAT).resolve(SHA256 + ".json"), file);
        assertArrayEquals(json, Files.readAllBytes(file));
        assertTrue(Files.isRegularFile(file.resolveSibling(SHA256 + ".json.sig")), "the signature is cached too");
        String path = FakeMappingStore.path(SHA256);
        assertEquals(List.of(path, path + ".sig"), store.requests());
        assertTrue(store.userAgents().stream().allMatch(agent -> agent.startsWith("Kraken/")), store.userAgents()
                .toString());
        assertEquals(List.of(), warnings);
    }

    @Test
    void rejectsATrustedSignatureOverOtherBytes() throws Exception {
        byte[] json = FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT);
        byte[] other = FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT + 1);
        store.publish(SHA256, json, store.sign(other));
        assertRejected("doesn't verify with a trusted key");
    }

    @Test
    void rejectsASignatureThatIsntBase64() {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT),
                "not base64 !".getBytes(StandardCharsets.US_ASCII));
        assertRejected("isn't base64");
    }

    @Test
    void rejectsAMappingSignedWithAnotherKey() throws Exception {
        byte[] json = FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT);
        store.publish(SHA256, json, FakeMappingStore.signature(FakeMappingStore.newKeyPair(), json));
        assertRejected("doesn't verify with a trusted key");
    }

    @Test
    void rejectsAMappingForAnotherExe() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, "cd".repeat(32), Mapping.FORMAT));
        assertRejected("another osclient.exe");
    }

    @Test
    void rejectsAMappingForAnotherVersion() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping("243.8", SHA256, Mapping.FORMAT));
        assertRejected("client 243.8");
    }

    @Test
    void rejectsAMappingInAnotherFormat() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT + 1));
        assertRejected("format " + (Mapping.FORMAT + 1));
    }

    @Test
    void rejectsAMappingOverTheSizeCap() throws Exception {
        byte[] padding = new byte[RemoteMappings.MAX_BYTES];
        Arrays.fill(padding, (byte) 'x');
        byte[] json = ("{\"version\": \"" + VERSION + "\", \"sha256\": \"" + SHA256 + "\", \"format\": "
                + Mapping.FORMAT + ", \"padding\": \"" + new String(padding, StandardCharsets.US_ASCII) + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        store.publish(SHA256, json);
        assertRejected("larger than");
    }

    @Test
    void findsNothingWhenNothingIsPublishedOrCached() {
        assertEquals(Optional.empty(), store.remote(cache).find(BUILD));
        assertEquals(List.of(FakeMappingStore.path(SHA256)), store.requests(), "no signature is asked for");
        assertFalse(Files.exists(cache.resolve("v" + Mapping.FORMAT)));
        assertEquals(List.of(), warnings, "an unpublished build is no warning");
    }

    @Test
    void treatsAMissingSignatureAsNotPublished() {
        store.put(FakeMappingStore.path(SHA256), 200, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT));
        assertEquals(Optional.empty(), store.remote(cache).find(BUILD));
        assertFalse(Files.exists(cache.resolve("v" + Mapping.FORMAT)));
    }

    @Test
    void usesTheCacheWhenTheStoreCantBeReached() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT));
        RemoteMappings remote = store.remote(cache);
        assertTrue(remote.find(BUILD).isPresent());
        store.close();

        Optional<Mapping> cached = remote.find(BUILD);

        assertTrue(cached.isPresent(), "the cached copy");
        assertEquals(SHA256, cached.get().sha256());
        assertTrue(warnings.stream().anyMatch(record -> record.getMessage().startsWith("Could not download")),
                "the failed download is logged");
    }

    @Test
    void usesTheCacheWhenTheStoreAnswersNotFoundOrAnError() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT));
        RemoteMappings remote = store.remote(cache);
        assertTrue(remote.find(BUILD).isPresent());

        store.put(FakeMappingStore.path(SHA256), 503, new byte[0]);
        assertTrue(remote.find(BUILD).isPresent(), "a server error falls back to the cache");
        store.put(FakeMappingStore.path(SHA256), 404, new byte[0]);
        assertTrue(remote.find(BUILD).isPresent(), "a 404 falls back to the cache");
    }

    @Test
    void rejectsATamperedCache() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT));
        RemoteMappings remote = store.remote(cache);
        assertTrue(remote.find(BUILD).isPresent());
        store.close();
        Path file = remote.cacheFile(BUILD);
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length / 2] ^= 1;
        Files.write(file, bytes);
        warnings.clear();

        assertEquals(Optional.empty(), remote.find(BUILD));
        assertTrue(warnings.stream().anyMatch(record -> record.getMessage().startsWith("Ignoring the cached mapping")
                && record.getMessage().contains("signature")), messages());
    }

    @Test
    void rejectsACachedMappingWithoutItsSignature() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT));
        RemoteMappings remote = store.remote(cache);
        assertTrue(remote.find(BUILD).isPresent());
        store.close();
        Path file = remote.cacheFile(BUILD);
        Files.delete(file.resolveSibling(file.getFileName() + ".sig"));

        assertEquals(Optional.empty(), remote.find(BUILD));
    }

    @Test
    void aCorrectedMappingReplacesTheCachedOne() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT));
        RemoteMappings remote = store.remote(cache);
        assertEquals(0xeb1030L, remote.find(BUILD).orElseThrow().global("client"));

        byte[] corrected = new String(FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT), StandardCharsets.UTF_8)
                .replace("0xeb1030", "0xeb1038").getBytes(StandardCharsets.UTF_8);
        store.publish(SHA256, corrected);

        assertEquals(0xeb1038L, remote.find(BUILD).orElseThrow().global("client"));
        assertArrayEquals(corrected, Files.readAllBytes(remote.cacheFile(BUILD)));
        store.close();
        assertEquals(0xeb1038L, remote.find(BUILD).orElseThrow().global("client"), "the cache holds the correction");
    }

    @Test
    void verifiesAMappingSignedWithOpenssl() throws Exception {
        String sha256 = "66a7db240dc193c03d642d80407e976c041e08f019a2bcc1fe8d8a676842353f";
        byte[] json = resource(sha256 + ".json");
        store.publish(sha256, json, resource(sha256 + ".json.sig"));
        String key = new String(resource("test-key.pub"), StandardCharsets.US_ASCII).strip();
        RemoteMappings remote = new RemoteMappings(store.base(), cache, List.of(key));

        Optional<Mapping> found = remote.find(new ClientBuild("243.9", sha256));

        assertTrue(found.isPresent(), messages());
        assertEquals(0xeb1030L, found.get().global("client"));
        assertArrayEquals(json, Files.readAllBytes(remote.cacheFile(new ClientBuild("243.9", sha256))));
    }

    @Test
    void trustsAKeyListedBesideAnother() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT));
        String other = Base64.getEncoder().encodeToString(FakeMappingStore.newKeyPair().getPublic()
                .getEncoded());
        RemoteMappings remote = new RemoteMappings(store.base(), cache, List.of(other, store.publicKey()));

        assertTrue(remote.find(BUILD).isPresent(), "either key of a rotation verifies");
    }

    @Test
    void theClientsOwnKeysAreEd25519Keys() {
        assertDoesNotThrow(() -> RemoteMappings.parseKeys(RemoteMappings.PUBLIC_KEYS));
        assertDoesNotThrow(() -> new RemoteMappings());
    }

    @Test
    void aKeyThatCantBeReadFailsTheLookupNotTheConstructor() throws Exception {
        store.publish(SHA256, FakeMappingStore.mapping(VERSION, SHA256, Mapping.FORMAT));
        assertThrows(IllegalArgumentException.class, () -> RemoteMappings.parseKeys(List.of("not a key")));
        RemoteMappings remote = new RemoteMappings(store.base(), cache, List.of("not a key"));

        assertEquals(Optional.empty(), remote.find(BUILD));
        assertEquals(List.of(), store.requests(), "nothing is fetched that can't be checked");
        assertTrue(warnings.stream().anyMatch(record -> record.getMessage().startsWith("Can't check")), messages());
    }

    /**
     * Checks that the store's mapping is refused: nothing found, nothing cached, and a WARNING naming the reason.
     *
     * @param reason part of the warning's text
     */
    private void assertRejected(String reason) {
        warnings.clear();
        RemoteMappings remote = store.remote(cache);
        assertEquals(Optional.empty(), remote.find(BUILD));
        assertFalse(Files.exists(remote.cacheFile(BUILD)), "nothing is cached");
        assertTrue(warnings.stream().anyMatch(record -> record.getMessage().contains(reason)), messages());
    }

    private String messages() {
        return warnings.stream().map(LogRecord::getMessage).toList().toString();
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = RemoteMappingsTest.class.getResourceAsStream("openssl/" + name)) {
            if (in == null) {
                throw new IOException("no test resource openssl/" + name);
            }
            return in.readAllBytes();
        }
    }
}
