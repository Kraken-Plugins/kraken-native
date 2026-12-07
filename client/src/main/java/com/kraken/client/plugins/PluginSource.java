package com.kraken.client.plugins;

/**
 * Where a plugin, or any class of the client or of a plugin, comes from.
 *
 * <p>It decides the names saved state is kept under ({@link #keyName}). The client's own classes keep their simple
 * names, so their settings carry over between versions. Classes from outside the client use their full names, so a
 * plugin from outside can't share a built-in plugin's on/off state or overlay places, nor those of another plugin with
 * the same simple name. The full name doesn't change with where a jar comes from, so a plugin keeps its state when it
 * moves from one source outside the client to another.
 */
public enum PluginSource {

    /**
     * Part of the client: a class in a {@code com.kraken.client} package on the client's class path, such as the
     * plugins the client finds under {@code com.kraken.client.plugins}.
     */
    BUILT_IN,

    /**
     * On the client's class path but not part of the client: a plugin named with {@code --plugin} or passed to
     * {@code KrakenClient.launch}, as when developing one.
     */
    CLASS_PATH,

    /**
     * From a jar in the sideloaded plugins folder; {@link SideloadedPlugins#jarOf} names the jar.
     */
    SIDELOADED;

    private static final String CLIENT_PACKAGE = "com.kraken.client.";

    /**
     * Where a class comes from.
     *
     * @param type the class
     * @return {@link #SIDELOADED} for a class from a sideloaded jar, whatever its package; otherwise {@link #BUILT_IN}
     *         for a class in a {@code com.kraken.client} package, {@link #CLASS_PATH} for any other
     */
    public static PluginSource of(Class<?> type) {
        if (SideloadedPlugins.jarOf(type) != null) {
            return SIDELOADED;
        }
        return type.getName().startsWith(CLIENT_PACKAGE) ? BUILT_IN : CLASS_PATH;
    }

    /**
     * The name a class's saved state is kept under, such as a plugin's on/off state or an overlay's place.
     *
     * @param type the class
     * @return its simple name if it's {@link #BUILT_IN}, otherwise its full name (with {@code $} before the name of a
     *         nested class)
     */
    public static String keyName(Class<?> type) {
        return of(type) == BUILT_IN ? type.getSimpleName() : type.getName();
    }
}
