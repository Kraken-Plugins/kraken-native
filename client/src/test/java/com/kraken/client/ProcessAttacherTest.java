package com.kraken.client;

import com.google.inject.Guice;
import com.kraken.api.ClientBuild;
import com.kraken.api.UnsupportedBuildException;
import com.kraken.api.eventbus.EventBus;
import com.kraken.api.mapping.Mapping;
import com.kraken.client.mapping.FakeMappingStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.kraken.api.TestSupport.SEED_SHA256;
import static com.kraken.api.TestSupport.SEED_VERSION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Finding the mapping to attach with: the {@code -Dkraken.mappings} folder alone when it is set, else a bundled mapping
 * made from the exe, else the published one, checking again while there's none. The published store is a loopback
 * server; the 241.3 test mapping is on the class path as a bundled mapping.
 */
class ProcessAttacherTest {
    /**
     * Newer than every bundled mapping, so a build of it isn't out of date.
     */
    private static final String NEW_VERSION = "999.1";
    private static final String OTHER_SHA256 = "ab".repeat(32);
    private static final Duration QUICK_RECHECK = Duration.ofMillis(50);

    @TempDir
    Path temp;

    private FakeMappingStore store;

    @BeforeEach
    void setUp() throws IOException, GeneralSecurityException {
        store = new FakeMappingStore();
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void aBundledMappingMadeFromTheExeWinsWithoutARequest() throws Exception {
        ProcessAttacher.Resolved resolved = attacher().resolve(new ClientBuild(SEED_VERSION, SEED_SHA256), null);

        assertEquals(ProcessAttacher.BUNDLED_MAPPINGS, resolved.source());
        assertEquals(SEED_SHA256, resolved.mapping().sha256());
        assertNull(resolved.file());
        assertEquals(List.of(), store.requests());
    }

    @Test
    void aBundledMappingFromAnotherExeFallsThroughToTheDownload() throws Exception {
        ClientBuild build = new ClientBuild(SEED_VERSION, OTHER_SHA256);
        store.publish(OTHER_SHA256, FakeMappingStore.mapping(SEED_VERSION, OTHER_SHA256, Mapping.FORMAT));

        ProcessAttacher.Resolved resolved = attacher().resolve(build, null);

        assertEquals(ProcessAttacher.DOWNLOADED_MAPPINGS, resolved.source());
        assertEquals(OTHER_SHA256, resolved.mapping().sha256());
        assertEquals(temp.resolve("cache").resolve("v" + Mapping.FORMAT).resolve(OTHER_SHA256 + ".json"),
                resolved.file());
        assertTrue(Files.isRegularFile(resolved.file()), "cached");
    }

    @Test
    void theMappingsFolderNeverDownloads() throws Exception {
        Path folder = Files.createDirectories(temp.resolve("mappings"));
        ClientBuild build = new ClientBuild(NEW_VERSION, OTHER_SHA256);
        store.publish(OTHER_SHA256, FakeMappingStore.mapping(NEW_VERSION, OTHER_SHA256, Mapping.FORMAT));
        ProcessAttacher attacher = attacher();

        assertThrows(UnsupportedBuildException.class, () -> attacher.resolve(build, folder.toString()));
        assertNull(attacher.mappingFor(ProcessHandle.current().pid(), build, folder.toString()), "no waiting");
        assertEquals(ProcessAttacher.State.UNSUPPORTED, attacher.getState());
        assertEquals("No mapping for client " + NEW_VERSION + ". Run the updater for it.", attacher.getDetail());

        Path file = folder.resolve(NEW_VERSION + ".json");
        Files.write(file, FakeMappingStore.mapping(NEW_VERSION, OTHER_SHA256, Mapping.FORMAT));
        ProcessAttacher.Resolved resolved = attacher.resolve(build, folder.toString());
        assertEquals(folder.toString(), resolved.source());
        assertEquals(file, resolved.file());

        assertEquals(List.of(), store.requests());
    }

    @Test
    void anOutOfDateGameChecksTheStoreOnceAndDoesNotWait() {
        ClientBuild build = new ClientBuild("200.1", OTHER_SHA256);
        ProcessAttacher attacher = attacher();

        assertNull(attacher.mappingFor(ProcessHandle.current().pid(), build, null));

        assertEquals(ProcessAttacher.State.UNSUPPORTED, attacher.getState());
        assertTrue(attacher.getDetail().startsWith("Client 200.1 is out of date"), attacher.getDetail());
        assertEquals(List.of(FakeMappingStore.path(OTHER_SHA256)), store.requests());
    }

    @Test
    void theRecheckFindsAMappingPublishedLaterAndAttaches() throws Exception {
        ClientBuild build = new ClientBuild(NEW_VERSION, OTHER_SHA256);
        byte[] json = FakeMappingStore.mapping(NEW_VERSION, OTHER_SHA256, Mapping.FORMAT);
        ProcessAttacher attacher = attacher();
        AtomicInteger checks = new AtomicInteger();
        AtomicReference<String> waiting = new AtomicReference<>();
        // Published just before the second check reads the store, after the first found nothing
        store.onRequest(path -> {
            if (path.endsWith(".json") && checks.incrementAndGet() == 2) {
                waiting.set(attacher.getState() + ": " + attacher.getDetail());
                try {
                    store.publish(OTHER_SHA256, json);
                } catch (GeneralSecurityException e) {
                    throw new IllegalStateException(e);
                }
            }
        });

        ProcessAttacher.Resolved resolved = assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> attacher.mappingFor(ProcessHandle.current().pid(), build, null));

        assertNotNull(resolved);
        assertEquals(2, checks.get());
        assertEquals("UNSUPPORTED: No mapping for client " + NEW_VERSION + " yet. Kraken checks every "
                + ProcessAttacher.RECHECK.toMinutes() + " minutes and attaches when one is published.", waiting.get());
        assertEquals(ProcessAttacher.DOWNLOADED_MAPPINGS, resolved.source());
        assertEquals(NEW_VERSION, resolved.mapping().version());
        assertEquals(ProcessAttacher.State.ATTACHING, attacher.getState(), "attaching with the published mapping");
    }

    @Test
    void theRecheckStopsWhenTheGameHasExited() throws Exception {
        String java = ProcessHandle.current().info().command().orElseThrow();
        Process exited = new ProcessBuilder(java, "-version").redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertTrue(exited.waitFor(30, TimeUnit.SECONDS));
        ProcessAttacher attacher = attacher();

        ProcessAttacher.Resolved resolved = assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> attacher.mappingFor(exited.pid(), new ClientBuild(NEW_VERSION, OTHER_SHA256), null));

        assertNull(resolved);
        assertEquals(List.of(FakeMappingStore.path(OTHER_SHA256)), store.requests(), "no check after the game exits");
    }

    private ProcessAttacher attacher() {
        return new ProcessAttacher(new File("osclient.exe"), new EventBus(), Guice.createInjector(),
                store.remote(temp.resolve("cache")), QUICK_RECHECK);
    }
}
