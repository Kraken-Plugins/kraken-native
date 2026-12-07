package com.kraken.client.plugins;

import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.Module;
import com.kraken.api.eventbus.EventBus;
import com.kraken.client.AttachedGame;
import com.kraken.client.KrakenConfig;
import com.kraken.client.SessionModule;
import com.kraken.client.plugins.config.ConfigManager;
import com.kraken.client.ui.overlay.Overlay;
import com.kraken.client.ui.overlay.OverlayManager;
import com.kraken.client.worldhopper.WorldHopperConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.awt.Point;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SideloadedPlugins} over jars compiled from source while the test runs, so that no class path the test has
 * holds their classes. The plugins in them report to {@link #events}.
 */
public class SideloadedPluginsTest {

    public static final List<String> events = new ArrayList<>();

    private static final String HELLO_PLUGIN = """
            package com.example.hello;

            import com.google.inject.Inject;
            import com.kraken.api.eventbus.EventBus;
            import com.kraken.api.eventbus.Subscribe;
            import com.kraken.client.plugins.Plugin;
            import com.kraken.client.plugins.PluginDescriptor;
            import com.kraken.client.plugins.SideloadedPluginsTest;

            @PluginDescriptor(name = "Hello")
            public class HelloPlugin extends Plugin {
                @Inject
                private EventBus bus;

                @Override
                protected void startUp() {
                    SideloadedPluginsTest.events.add("start Hello, bus " + (bus != null) + ", " + Greeting.text());
                }

                @Subscribe
                public void onPing(SideloadedPluginsTest.Ping ping) {
                    SideloadedPluginsTest.events.add("Hello got " + ping.text());
                }

                @PluginDescriptor(name = "Nested")
                public static class NestedPlugin extends Plugin {
                }
            }
            """;

    private static final String GREETING = """
            package com.example.hello;

            class Greeting {
                static String text() {
                    return "hi";
                }
            }
            """;

    private static final String HIDDEN_PLUGIN = """
            package com.example.hello;

            @com.kraken.client.plugins.PluginDescriptor(name = "Hidden")
            class HiddenPlugin extends com.kraken.client.plugins.Plugin {
            }
            """;

    @TempDir
    Path dir;

    private Path folder;
    private final List<Class<?>> sideloaded = new ArrayList<>();
    private ScheduledExecutorService scheduler;
    private EventBus bus;
    private ConfigManager config;
    private Injector parent;
    private PluginManager manager;

    /**
     * What a plugin hands the plugins that depend on it, in {@link HostPlugin}'s public module.
     */
    public interface Greeter {

        /**
         * A greeting.
         *
         * @return the greeting
         */
        String greet();
    }

    /**
     * An event sideloaded plugins subscribe to.
     *
     * @param text what it says
     */
    public record Ping(String text) {
    }

    /**
     * A plugin the client has, which sideloaded plugins can depend on.
     */
    @PluginDescriptor(name = "Host")
    public static class HostPlugin extends Plugin {
        @Override
        protected Module getPublicModule() {
            return binder -> binder.bind(Greeter.class).toInstance(() -> "hello from the host");
        }
    }

    @BeforeEach
    void setUp() {
        events.clear();
        folder = dir.resolve("sideloaded-plugins");
        scheduler = Executors.newSingleThreadScheduledExecutor();
        bus = new EventBus();
        config = new ConfigManager(dir.resolve("settings.properties"), scheduler, bus);
        Injector root = Guice.createInjector(binder -> {
            binder.bind(EventBus.class).toInstance(bus);
            binder.bind(ConfigManager.class).toInstance(config);
            binder.bind(KrakenConfig.class).toInstance(config.getConfig(KrakenConfig.class));
            binder.bind(WorldHopperConfig.class).toInstance(config.getConfig(WorldHopperConfig.class));
            binder.bind(ScheduledExecutorService.class).toInstance(scheduler);
        });
        parent = root.createChildInjector(new SessionModule(AttachedGame.session(bus), 0));
        manager = new PluginManager(bus, config, Runnable::run, false);
    }

    @AfterEach
    void tearDown() throws IOException {
        manager.stopPlugins();
        scheduler.shutdownNow();
        // A jar plugins came from stays open, and Windows won't delete an open file
        for (Class<?> clazz : sideloaded) {
            if (clazz.getClassLoader() instanceof URLClassLoader loader) {
                loader.close();
            }
        }
    }

    /**
     * Loads the plugins folder, keeping the classes so their jars can be closed after the test.
     *
     * @return the plugin classes
     */
    private List<Class<?>> load() {
        List<Class<?>> classes = SideloadedPlugins.load(folder);
        sideloaded.addAll(classes);
        return classes;
    }

    /**
     * Compiles classes from source against the test's class path and packs them into a jar in the plugins folder.
     *
     * @param name      the jar's file name
     * @param sources   each class's source, by fully qualified class name
     * @param classPath more jars to compile against
     * @return the jar
     * @throws IOException if a file can't be written
     */
    private Path jar(String name, Map<String, String> sources, Path... classPath) throws IOException {
        Path work = Files.createTempDirectory(dir, "build");
        Path classes = work.resolve("classes");
        StringBuilder path = new StringBuilder(System.getProperty("java.class.path"));
        for (Path extra : classPath) {
            path.append(File.pathSeparator).append(extra);
        }
        List<String> args = new ArrayList<>(List.of("-proc:none", "-encoding", "UTF-8",
                "-classpath", path.toString(), "-d", classes.toString()));
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = work.resolve("src").resolve(source.getKey().replace('.', '/') + ".java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue());
            args.add(file.toString());
        }
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int status = ToolProvider.getSystemJavaCompiler().run(null, null, errors, args.toArray(String[]::new));
        assertEquals(0, status, errors.toString(StandardCharsets.UTF_8));

        Files.createDirectories(folder);
        Path jar = folder.resolve(name);
        try (OutputStream file = Files.newOutputStream(jar);
             JarOutputStream out = new JarOutputStream(file);
             Stream<Path> files = Files.walk(classes)) {
            for (Path classFile : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                out.putNextEntry(new JarEntry(classes.relativize(classFile).toString().replace('\\', '/')));
                Files.copy(classFile, out);
                out.closeEntry();
            }
        }
        return jar;
    }

    private Path helloJar() throws IOException {
        return jar("hello.jar", Map.of("com.example.hello.HelloPlugin", HELLO_PLUGIN,
                "com.example.hello.Greeting", GREETING, "com.example.hello.HiddenPlugin", HIDDEN_PLUGIN));
    }

    private static List<String> names(List<Class<?>> classes) {
        return classes.stream().map(Class::getName).toList();
    }

    private Plugin plugin(String name) {
        return manager.getPlugins().stream().filter(p -> p.getName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void loadsAJarsTopLevelPluginsThroughAClassLoaderOfItsOwn() throws IOException {
        helloJar();
        Files.writeString(folder.resolve("notes.txt"), "not a jar");

        List<Class<?>> classes = load();
        assertEquals(List.of("com.example.hello.HelloPlugin"), names(classes),
                "the nested and the package-private plugins are left out");
        ClassLoader loader = classes.get(0).getClassLoader();
        assertNotSame(SideloadedPlugins.class.getClassLoader(), loader);
        assertEquals("hello.jar", loader.getName());
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.example.hello.HelloPlugin"),
                "not on the test's class path");
    }

    @Test
    void sideloadedPluginsStartWithTheirInjectionsAndSubscribers() throws IOException {
        helloJar();
        manager.loadPlugins(parent, load());
        manager.startPlugins();
        bus.post(new Ping("running"));

        assertEquals(List.of("Hello"), manager.getPlugins().stream().map(Plugin::getName).toList());
        assertEquals(List.of("start Hello, bus true, hi", "Hello got running"), events);
    }

    @Test
    void theNewestJarWinsWhenSeveralHoldAPluginClass() throws IOException {
        String source = """
                package com.example.dup;

                @com.kraken.client.plugins.PluginDescriptor(name = "%s")
                public class DupPlugin extends com.kraken.client.plugins.Plugin {
                }
                """;
        Path older = jar("dup-1.0.jar", Map.of("com.example.dup.DupPlugin", source.formatted("Dup 1.0")));
        Path newer = jar("dup-1.1.jar", Map.of("com.example.dup.DupPlugin", source.formatted("Dup 1.1")));
        Files.setLastModifiedTime(older, FileTime.fromMillis(1_700_000_000_000L));
        Files.setLastModifiedTime(newer, FileTime.fromMillis(1_800_000_000_000L));

        List<Class<?>> classes = load();
        assertEquals(1, classes.size());
        assertEquals("Dup 1.1", classes.get(0).getAnnotation(PluginDescriptor.class).name(),
                "by modification time, though the older jar's name sorts first");
    }

    @Test
    void aPluginClassTheClientHasAlreadyIsNotTakenFromTheJar() throws IOException {
        jar("impostor.jar", Map.of(
                "com.kraken.client.plugins.tickcounter.TickCounterPlugin", """
                        package com.kraken.client.plugins.tickcounter;

                        @com.kraken.client.plugins.PluginDescriptor(name = "Impostor")
                        public class TickCounterPlugin extends com.kraken.client.plugins.Plugin {
                        }
                        """,
                "com.example.own.OwnPlugin", """
                        package com.example.own;

                        @com.kraken.client.plugins.PluginDescriptor(name = "Own")
                        public class OwnPlugin extends com.kraken.client.plugins.Plugin {
                        }
                        """));

        assertEquals(List.of("com.example.own.OwnPlugin"), names(load()));
    }

    @Test
    void aPluginCanDependOnTheClientsPluginsAndItsOwnJarsButNotAnotherJars() throws IOException {
        Path a = jar("a.jar", Map.of(
                "com.example.a.APlugin", """
                        package com.example.a;

                        import com.google.inject.Inject;
                        import com.google.inject.Module;
                        import com.kraken.client.plugins.*;

                        @PluginDescriptor(name = "A")
                        @PluginDependency(SideloadedPluginsTest.HostPlugin.class)
                        public class APlugin extends Plugin {
                            @Inject
                            private SideloadedPluginsTest.Greeter greeter;

                            @Override
                            protected void startUp() {
                                SideloadedPluginsTest.events.add("start A, " + greeter.greet());
                            }

                            @Override
                            protected Module getPublicModule() {
                                return binder -> {
                                };
                            }
                        }
                        """,
                "com.example.a.BesidePlugin", """
                        package com.example.a;

                        import com.kraken.client.plugins.*;

                        @PluginDescriptor(name = "Beside")
                        @PluginDependency(APlugin.class)
                        public class BesidePlugin extends Plugin {
                            @Override
                            protected void startUp() {
                                SideloadedPluginsTest.events.add("start Beside");
                            }
                        }
                        """));
        jar("b.jar", Map.of("com.example.b.BPlugin", """
                package com.example.b;

                import com.kraken.client.plugins.*;

                @PluginDescriptor(name = "B")
                @PluginDependency(com.example.a.APlugin.class)
                public class BPlugin extends Plugin {
                }
                """), a);

        manager.loadPlugins(parent, List.of(HostPlugin.class));
        List<Class<?>> classes = load();
        assertEquals(3, classes.size(), names(classes).toString());
        manager.loadPlugins(parent, classes);
        manager.startPlugins();

        assertEquals(List.of("Host", "A", "Beside"), manager.getPlugins().stream().map(Plugin::getName).toList(),
                "B can't see A, which is in another jar");
        assertEquals(List.of("start A, hello from the host", "start Beside"), events);
    }

    @Test
    void jarsWithoutPluginsAreSkipped() throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("broken.jar"), "not a zip");
        jar("library.jar", Map.of("com.example.lib.Util", "package com.example.lib; public class Util {}"));
        helloJar();

        assertEquals(List.of("com.example.hello.HelloPlugin"), names(load()));
    }

    @Test
    void aPluginWhoseClassesDontLinkIsSkipped() throws IOException {
        Path library = jar("library.jar", Map.of("com.example.lib.Base", """
                package com.example.lib;

                public abstract class Base extends com.kraken.client.plugins.Plugin {
                }
                """));
        jar("needs-library.jar", Map.of("com.example.needy.NeedyPlugin", """
                package com.example.needy;

                @com.kraken.client.plugins.PluginDescriptor(name = "Needy")
                public class NeedyPlugin extends com.example.lib.Base {
                }
                """), library);
        helloJar();

        assertEquals(List.of("com.example.hello.HelloPlugin"), names(load()),
                "its superclass is in another jar, which its class loader can't see");
    }

    @Test
    void aSideloadedPluginNamesItsJarAndKeepsItsSwitchUnderItsFullName() throws IOException {
        Path jar = helloJar();
        manager.loadPlugins(parent, load());
        Plugin hello = plugin("Hello");
        assertEquals(PluginSource.SIDELOADED, hello.getSource());
        assertEquals(jar, SideloadedPlugins.jarOf(hello.getClass()));

        manager.setPluginEnabled(hello, false);
        config.flush();
        assertTrue(Files.readString(dir.resolve("settings.properties"))
                .contains("kraken.com.example.hello.helloplugin=false"));
    }

    @Test
    void aSideloadedPluginWithABuiltInPluginsSimpleNameHasASwitchOfItsOwn() throws IOException {
        jar("tick.jar", Map.of("com.example.tick.TickCounterPlugin", """
                package com.example.tick;

                @com.kraken.client.plugins.PluginDescriptor(name = "Another tick counter", enabledByDefault = false)
                public class TickCounterPlugin extends com.kraken.client.plugins.Plugin {
                }
                """));
        manager.loadCorePlugins(parent);
        manager.loadPlugins(parent, load());
        Plugin builtIn = plugin("Tick Counter");
        Plugin sideloaded = plugin("Another tick counter");
        assertEquals(PluginSource.BUILT_IN, builtIn.getSource());

        manager.setPluginEnabled(sideloaded, true);
        assertTrue(manager.isPluginEnabled(sideloaded));
        assertFalse(manager.isPluginEnabled(builtIn), "the built-in one keeps its own switch");
    }

    @Test
    void aSideloadedPluginsOverlaysAreSavedUnderTheirFullNames() throws Exception {
        jar("count.jar", Map.of(
                "com.example.count.CountPlugin", """
                        package com.example.count;

                        @com.kraken.client.plugins.PluginDescriptor(name = "Count")
                        public class CountPlugin extends com.kraken.client.plugins.Plugin {
                        }
                        """,
                "com.example.count.CountOverlay", """
                        package com.example.count;

                        public class CountOverlay extends com.kraken.client.ui.overlay.Overlay {
                            @Override
                            public java.awt.Dimension render(java.awt.Graphics2D graphics) {
                                return null;
                            }
                        }
                        """));
        Class<?> plugin = load().get(0);
        Overlay overlay = (Overlay) plugin.getClassLoader().loadClass("com.example.count.CountOverlay")
                .getDeclaredConstructor().newInstance();
        assertEquals("com.example.count.CountOverlay", overlay.getName());

        OverlayManager overlays = new OverlayManager(config);
        overlays.add(overlay);
        overlay.setPreferredLocation(new Point(40, 60));
        overlays.saveOverlay(overlay);
        assertEquals("40:60", config.getConfiguration(OverlayManager.CONFIG_GROUP,
                "com.example.count.CountOverlay_preferredLocation"));
        assertNull(config.getConfiguration(OverlayManager.CONFIG_GROUP, "CountOverlay_preferredLocation"));
    }

    @Test
    void theClientsOwnClassesAreBuiltInAndOthersOnTheClassPathAreNot() throws IOException {
        assertEquals(PluginSource.BUILT_IN, PluginSource.of(PluginManager.class));
        assertEquals("PluginManager", PluginSource.keyName(PluginManager.class));

        Path jar = helloJar();
        try (URLClassLoader plain = new URLClassLoader(new URL[]{jar.toUri().toURL()},
                SideloadedPlugins.class.getClassLoader())) {
            Class<?> hello = Class.forName("com.example.hello.HelloPlugin", false, plain);
            Class<?> nested = Class.forName("com.example.hello.HelloPlugin$NestedPlugin", false, plain);
            assertEquals(PluginSource.CLASS_PATH, PluginSource.of(hello), "as for a --plugin class");
            assertNull(SideloadedPlugins.jarOf(hello));
            assertEquals("com.example.hello.HelloPlugin", PluginSource.keyName(hello));
            assertEquals("com.example.hello.HelloPlugin$NestedPlugin", PluginSource.keyName(nested));
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void aMissingFolderIsCreated() {
        Path missing = dir.resolve("not").resolve("yet");
        assertEquals(List.of(), SideloadedPlugins.load(missing));
        assertTrue(Files.isDirectory(missing));
    }
}
