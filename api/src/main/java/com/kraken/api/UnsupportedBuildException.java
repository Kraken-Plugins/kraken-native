package com.kraken.api;

import java.util.Collection;
import java.util.List;

/**
 * Thrown when there is no usable mapping for the client build that is running: none for its version, or the one for its
 * version was made from another binary. {@link #outdated()} tells a client older than the newest mapping, which updating
 * the client through the Jagex Launcher fixes, from one the mappings don't cover yet.
 */
public class UnsupportedBuildException extends RuntimeException {
    private final String version;
    private final String sha256;
    private final List<String> supported;

    /**
     * Creates the exception for a build whose mapping was found but can't be used.
     *
     * @param build  the running client's build
     * @param reason why the mapping can't be used
     */
    public UnsupportedBuildException(ClientBuild build, String reason) {
        this(build, reason, List.of());
    }

    /**
     * Creates the exception for a build with no mapping where it was looked for.
     *
     * @param build     the running client's build
     * @param reason    why there is no mapping, e.g. that there is no file for its version
     * @param supported the versions there are mappings for where it was looked for; strings that aren't versions are
     *                  left out
     */
    public UnsupportedBuildException(ClientBuild build, String reason, Collection<String> supported) {
        super(message(build, reason, versions(supported)));
        this.version = build.version();
        this.sha256 = build.sha256();
        this.supported = versions(supported);
    }

    /**
     * The running client's version.
     *
     * @return the version, e.g. {@code "241.3"}
     */
    public String version() {
        return version;
    }

    /**
     * The running client's SHA-256.
     *
     * @return the hash of the exe, in hex
     */
    public String sha256() {
        return sha256;
    }

    /**
     * The versions there are mappings for where the build's mapping was looked for.
     *
     * @return the versions, oldest first; empty when the build's mapping was found but made from another binary
     */
    public List<String> supported() {
        return supported;
    }

    /**
     * Whether the running client is older than the newest version with a mapping. The Jagex Launcher installs the
     * newest client, so updating the client through it fixes this, not a new mapping.
     *
     * @return true if a newer version than the client's has a mapping
     */
    public boolean outdated() {
        return outdated(version, supported);
    }

    private static boolean outdated(String version, List<String> supported) {
        return ClientBuild.isVersion(version) && !supported.isEmpty()
                && ClientBuild.VERSION_ORDER.compare(version, supported.getLast()) < 0;
    }

    private static List<String> versions(Collection<String> supported) {
        return supported.stream().filter(ClientBuild::isVersion).distinct().sorted(ClientBuild.VERSION_ORDER).toList();
    }

    private static String message(ClientBuild build, String reason, List<String> supported) {
        String message = "No mapping for client " + build.version() + " (build " + build.sha256().substring(0, 16)
                + "): " + reason;
        if (!supported.isEmpty()) {
            message += " (mappings for " + String.join(", ", supported) + ")";
        }
        if (outdated(build.version(), supported)) {
            message += "; the client is out of date, update it through the Jagex Launcher";
        }
        return message;
    }
}
