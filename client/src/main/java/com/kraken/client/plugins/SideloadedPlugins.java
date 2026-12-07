package com.kraken.client.plugins;

import io.github.classgraph.ClassGraph;
import io.github.classgraph.ClassInfo;
import io.github.classgraph.ScanResult;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.java.Log;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.stream.Stream;

/**
 * Loads plugins from the jars in a folder: {@link #FOLDER} in the client.
 *
 * <ul>
 *   <li><b>Plugins</b> are a jar's public top-level classes with a {@link PluginDescriptor}, in any package, as for
 *       the bundled plugins. Libraries the client doesn't have go in the same jar as the plugin (a fat jar).
 *   <li><b>Class loaders.</b> Each jar gets a class loader of its own, whose parent is the client's. A jar's classes
 *       see the client, the API, the client's libraries and the jar's other classes, never another jar's: a plugin can
 *       depend on a bundled plugin or on one in its own jar, not on one in another jar. A class the client has
 *       already, such as a bundled plugin or a library, always comes from the client, not the jar.
 *   <li><b>Order.</b> The most recently modified jar comes first. A plugin class that is in several jars is loaded
 *       from the first of them and skipped in the others, so the newest build of a plugin wins.
 * </ul>
 *
 * <p>A jar that plugins were loaded from stays open while the client runs, so Windows won't let it be replaced or
 * deleted until the client closes. A jar with no plugins to load is closed again at once.
 */
@Log(topic = "kraken")
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SideloadedPlugins {

    /**
     * The folder the client loads plugin jars from: {@code ~/.kraken-native/sideloaded-plugins}.
     */
    public static final Path FOLDER =
            Path.of(System.getProperty("user.home"), ".kraken-native", "sideloaded-plugins");

    /**
     * Loads the plugin classes in a folder's jars, creating the folder if it doesn't exist. A jar that can't be read,
     * a class that can't be loaded, and a plugin class that the client or a newer jar has already, are logged and
     * skipped. Never throws.
     *
     * @param folder the folder to load from; jars in its subfolders are left alone
     * @return the plugin classes, newest jar first, for {@link PluginManager#loadPlugins}
     */
    public static List<Class<?>> load(Path folder) {
        List<Path> jars;
        try {
            Files.createDirectories(folder);
            jars = jars(folder);
        } catch (IOException | RuntimeException e) {
            log.log(Level.WARNING, "Can't read the sideloaded plugins folder " + folder, e);
            return List.of();
        }
        Map<String, Path> taken = new HashMap<>();
        List<Class<?>> classes = new ArrayList<>();
        for (Path jar : jars) {
            classes.addAll(loadJar(jar, taken));
        }
        return classes;
    }

    /**
     * The jars directly in a folder, most recently modified first, then by name. A jar whose modification time can't be
     * read is logged and left out.
     *
     * @param folder the folder
     * @return the jars
     * @throws IOException if the folder can't be listed
     */
    private static List<Path> jars(Path folder) throws IOException {
        List<Jar> jars = new ArrayList<>();
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.endsWith(".jar") && Files.isRegularFile(file)) {
                    try {
                        jars.add(new Jar(file, Files.getLastModifiedTime(file)));
                    } catch (IOException e) {
                        log.log(Level.WARNING, "Can't read sideloaded jar " + file.getFileName(), e);
                    }
                }
            }
        }
        jars.sort(Comparator.comparing(Jar::modified).reversed()
                .thenComparing(jar -> jar.path().getFileName().toString()));
        return jars.stream().map(Jar::path).toList();
    }

    /**
     * Loads one jar's plugin classes through a class loader of its own, which is closed again if none of them load.
     *
     * @param jar   the jar
     * @param taken the plugin classes loaded from earlier jars, by class name, with the jar each came from; this jar's
     *              are added
     * @return the jar's plugin classes
     */
    private static List<Class<?>> loadJar(Path jar, Map<String, Path> taken) {
        String name = jar.getFileName().toString();
        List<String> pluginNames;
        JarLoader loader;
        try (ScanResult scan = new ClassGraph().overrideClasspath(jar.toString()).enableAnnotationInfo().scan()) {
            pluginNames = scan.getClassesWithAnnotation(PluginDescriptor.class.getName()).stream()
                    .filter(info -> !info.isInnerClass())
                    .map(ClassInfo::getName)
                    .toList();
            loader = new JarLoader(jar);
        } catch (MalformedURLException | RuntimeException e) {
            log.log(Level.WARNING, "Can't read sideloaded jar " + name, e);
            return List.of();
        }

        List<Class<?>> classes = new ArrayList<>();
        List<String> inClient = new ArrayList<>();
        for (String className : pluginNames) {
            Path earlier = taken.get(className);
            if (earlier != null) {
                log.warning("Not loading " + className + " from " + name + ": it's loaded from "
                        + earlier.getFileName());
                continue;
            }
            try {
                Class<?> clazz = Class.forName(className, false, loader);
                if (clazz.getClassLoader() != loader) {
                    inClient.add(className);
                } else {
                    taken.put(className, jar);
                    classes.add(clazz);
                }
            } catch (ClassNotFoundException | LinkageError e) {
                log.log(Level.WARNING, "Can't load " + className + " from " + name, e);
            }
        }

        if (!inClient.isEmpty()) {
            log.warning("Not loading " + String.join(", ", inClient) + " from " + name + ": the client has "
                    + (inClient.size() == 1 ? "it" : "them") + " already");
        }
        if (pluginNames.isEmpty()) {
            log.warning("Sideloaded jar " + name + " has no plugins. A plugin's libraries go in the plugin's own jar,"
                    + " since jars can't use each other's classes");
        }
        if (classes.isEmpty()) {
            close(loader, name);
        } else {
            log.info("Sideloaded " + classes.stream().map(Class::getSimpleName).toList() + " from " + name);
        }
        return classes;
    }

    /**
     * The sideloaded jar a class was loaded from.
     *
     * @param type the class
     * @return the jar, or null if the class isn't from a sideloaded jar
     */
    public static Path jarOf(Class<?> type) {
        return type.getClassLoader() instanceof JarLoader loader ? loader.jar : null;
    }

    private static void close(URLClassLoader loader, String name) {
        try {
            loader.close();
        } catch (IOException e) {
            log.log(Level.FINE, "Can't close the class loader of " + name, e);
        }
    }

    /**
     * A jar in the folder.
     *
     * @param path     where it is
     * @param modified when it was last modified
     */
    private record Jar(Path path, FileTime modified) {
    }

    /**
     * The class loader of one jar, named after the jar's file, whose parent is the client's class loader.
     */
    private static final class JarLoader extends URLClassLoader {

        static {
            registerAsParallelCapable();
        }

        private final Path jar;

        /**
         * Creates the class loader.
         *
         * @param jar the jar its classes come from
         * @throws MalformedURLException if the jar's path can't be made a URL
         */
        JarLoader(Path jar) throws MalformedURLException {
            super(jar.getFileName().toString(), new URL[]{jar.toUri().toURL()},
                    SideloadedPlugins.class.getClassLoader());
            this.jar = jar;
        }
    }
}
