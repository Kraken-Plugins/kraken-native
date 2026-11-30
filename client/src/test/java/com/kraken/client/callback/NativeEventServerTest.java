package com.kraken.client.callback;

import com.google.inject.Guice;
import com.google.inject.Injector;
import com.kraken.api.eventbus.EventBus;
import com.kraken.client.AttachedGame;
import com.kraken.client.KrakenConfig;
import com.kraken.client.SessionModule;
import com.kraken.client.plugins.config.ConfigManager;
import com.kraken.client.worldhopper.WorldHopperConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NativeEventServer#connect}: the client doesn't run without the hook, so a DLL that can't be found fails the
 * connect instead of leaving a session without one.
 */
class NativeEventServerTest {

    private static final String DLL_PROP = "kraken.hook.dll";

    @TempDir
    Path dir;

    private ScheduledExecutorService scheduler;
    private Injector session;

    @BeforeEach
    void setUp() {
        scheduler = Executors.newSingleThreadScheduledExecutor();
        EventBus bus = new EventBus();
        ConfigManager config = new ConfigManager(dir.resolve("settings.properties"), scheduler, bus);
        session = Guice.createInjector(binder -> {
            binder.bind(EventBus.class).toInstance(bus);
            binder.bind(ConfigManager.class).toInstance(config);
            binder.bind(KrakenConfig.class).toInstance(config.getConfig(KrakenConfig.class));
            binder.bind(WorldHopperConfig.class).toInstance(config.getConfig(WorldHopperConfig.class));
            binder.bind(ScheduledExecutorService.class).toInstance(scheduler);
        }).createChildInjector(new SessionModule(AttachedGame.session(bus), 1234L));
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(DLL_PROP);
        scheduler.shutdownNow();
    }

    @Test
    void aDllThatIsntThereFailsTheConnect() {
        Path missing = dir.resolve("missing.dll");
        System.setProperty(DLL_PROP, missing.toString());
        NativeEventServer server = session.getInstance(NativeEventServer.class);

        IllegalStateException failure = assertThrows(IllegalStateException.class, server::connect);
        assertTrue(failure.getMessage().contains(missing.toString()), failure.getMessage());
        assertNull(server.getReport(), "nothing connected");
    }
}
