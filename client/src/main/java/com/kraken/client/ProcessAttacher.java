package com.kraken.client;

import com.google.inject.Inject;
import com.google.inject.Injector;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.kraken.api.ClientBuild;
import com.kraken.api.GameSession;
import com.kraken.api.UnsupportedBuildException;
import com.kraken.api.eventbus.EventBus;
import com.kraken.api.mapping.Mapping;
import com.kraken.client.callback.NativeEventServer;
import com.kraken.client.mapping.RemoteMappings;
import lombok.Getter;
import lombok.extern.java.Log;

import javax.swing.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Attaches a {@link GameSession} to the running osclient.exe. {@link #start} reads the exe's build and finds its
 * mapping: the {@code -Dkraken.mappings} folder's when that is set, else the bundled one if it was made from this exe,
 * else the published one ({@link RemoteMappings}). With none, it checks for a published one every {@link #RECHECK}
 * while the game runs. Then it attaches in the background (retrying while the client boots), posting the game events
 * on the client's {@link EventBus}. Once attached it creates the session injector, a child of the client's injector with the
 * {@link SessionModule} bindings (the {@link GameSession}, its {@code Client} and {@code Mapping}), and injects the
 * native hook ({@link NativeEventServer#connect}). The client works through the hook, so an attach whose hook fails
 * is a failed attach. Then it hands the session injector to the attach listeners, which load the plugins under it,
 * and each API poll to every poll listener.
 *
 * <p>Components that exist before the game does (the frame, the dev tools, the overlay renderer) follow the state and
 * polls through the listeners here.
 */
@Log(topic = "kraken")
@Singleton
public final class ProcessAttacher {

    /**
     * Where attaching has got to.
     */
    public enum State {

        /**
         * The game hasn't started yet.
         */
        WAITING,

        /**
         * Attaching to the running game.
         */
        ATTACHING,

        /**
         * Attached: the API reads the game and the native hook is connected.
         */
        ATTACHED,

        /**
         * There's no mapping for the game's build, or the game is older than the mappings. Without
         * {@code -Dkraken.mappings}, and with a game that isn't older, this goes back to {@link #ATTACHING} once a
         * mapping for the build is published.
         */
        UNSUPPORTED,

        /**
         * Attaching failed; the console says why.
         */
        FAILED
    }

    /**
     * {@link #getMappingSource()} for the API's bundled mappings.
     */
    public static final String BUNDLED_MAPPINGS = "bundled";

    /**
     * {@link #getMappingSource()} for a mapping downloaded from the published store, or its cached copy.
     */
    public static final String DOWNLOADED_MAPPINGS = "downloaded";

    /**
     * How often the store is checked again for a published mapping while there's none for the game's build.
     */
    static final Duration RECHECK = Duration.ofMinutes(10);

    private static final int ATTEMPTS = 20;
    private static final long RETRY_MS = 500;
    private static final int BUILD_CHARS = 12;

    private final File exe;
    private final EventBus eventBus;
    private final Injector injector;
    private final RemoteMappings remote;
    private final Duration recheck;
    private final List<Runnable> stateListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<Injector>> attachListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<GameSession>> pollListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<GameSession>> frameListeners = new CopyOnWriteArrayList<>();
    private volatile GameSession session;

    /**
     * The attach state.
     */
    @Getter
    private volatile State state = State.WAITING;

    /**
     * One line describing {@link #getState()}, for status bars.
     */
    @Getter
    private volatile String detail = "Waiting for the client to start…";

    /**
     * The game's process id, 0 until {@link #start}.
     */
    @Getter
    private volatile long pid;

    /**
     * The game binary's build, null until it has been read.
     */
    @Getter
    private volatile ClientBuild build;

    /**
     * Where the mapping came from: {@link #BUNDLED_MAPPINGS}, {@link #DOWNLOADED_MAPPINGS}, or the folder
     * {@code -Dkraken.mappings} names. Null until the mapping has been found.
     */
    @Getter
    private volatile String mappingSource;

    /**
     * The file the mapping was read from: the cached copy of a downloaded mapping, or {@code <version>.json} in the
     * {@code -Dkraken.mappings} folder. Null for a bundled mapping, and until the mapping has been found.
     */
    @Getter
    private volatile Path mappingFile;

    /**
     * Creates the attacher.
     *
     * @param exe      the game binary, whose build picks the mapping
     * @param eventBus the client's bus, where the game events and state changes are posted
     * @param injector the client's injector, parent of the session injector
     * @param remote   the published mappings, for a build no bundled mapping covers
     */
    @Inject
    ProcessAttacher(@Named("exe") File exe, EventBus eventBus, Injector injector, RemoteMappings remote) {
        this(exe, eventBus, injector, remote, RECHECK);
    }

    /**
     * Creates the attacher with another interval between checks for a published mapping.
     *
     * @param exe      the game binary, whose build picks the mapping
     * @param eventBus the client's bus, where the game events and state changes are posted
     * @param injector the client's injector, parent of the session injector
     * @param remote   the published mappings, for a build no bundled mapping covers
     * @param recheck  how long to wait between checks while there's no mapping
     */
    ProcessAttacher(File exe, EventBus eventBus, Injector injector, RemoteMappings remote, Duration recheck) {
        this.exe = exe;
        this.eventBus = eventBus;
        this.injector = injector;
        this.remote = remote;
        this.recheck = recheck;
    }

    /**
     * Attaches to the game off the calling thread. Called by the launcher once osclient.exe is running.
     *
     * @param pid the game's process id
     */
    public void start(long pid) {
        this.pid = pid;
        Thread attach = new Thread(() -> attach(pid), "kraken-api-attach");
        attach.setDaemon(true);
        attach.start();
    }

    /**
     * The attached API.
     *
     * @return the API, or null until {@link State#ATTACHED}
     */
    public GameSession attached() {
        return session;
    }

    /**
     * Whether the API is attached.
     *
     * @return true in {@link State#ATTACHED}
     */
    public boolean isAttached() {
        return state == State.ATTACHED;
    }

    /**
     * Runs a listener on the EDT whenever the state changes.
     *
     * @param listener the listener
     */
    public void addStateListener(Runnable listener) {
        stateListeners.add(listener);
    }

    /**
     * Runs a listener once the API attaches and the native hook is connected, on the attach thread before the API's
     * first poll. A listener added after that never runs; check {@link #attached()} as well.
     *
     * @param listener takes the session injector, which binds the attached {@link GameSession}, its {@code Client}
     *                 and {@code Mapping} ({@link SessionModule})
     */
    public void addAttachListener(Consumer<Injector> listener) {
        attachListeners.add(listener);
    }

    /**
     * Runs a listener on the API poll thread after every poll (about every 150 ms) once attached. It may read the game
     * through the API, but must hand any UI work to the EDT.
     *
     * @param listener takes the attached API
     */
    public void addPollListener(Consumer<GameSession> listener) {
        pollListeners.add(listener);
    }

    /**
     * Runs a listener on the API poll thread at the end of every poll (about every 20 ms, and on each
     * {@link GameSession#requestFrame}) once attached, after the poll's events and tasks and before the poll listeners.
     * The plugin overlay renderer draws its frames from here.
     * The listener should catch its own errors: one that throws is logged on every poll.
     *
     * @param listener takes the attached API
     */
    public void addFrameListener(Consumer<GameSession> listener) {
        frameListeners.add(listener);
    }

    /**
     * Attaches to the game, builds the session injector, injects the native hook and starts the API's poll loop. Runs
     * on the attach thread.
     *
     * @param pid the game's process id
     */
    private void attach(long pid) {
        setState(State.ATTACHING, attachingDetail(pid));
        ClientBuild build;
        try {
            // The exe and its mapping don't change while the game runs, so they're read once rather than on every try
            build = ClientBuild.of(exe.toPath());
        } catch (IOException | RuntimeException e) {
            log.log(Level.WARNING, "Could not read the build of " + exe, e);
            setState(State.FAILED, "Could not read the client's build or mapping. See the console.");
            return;
        }
        this.build = build;
        Resolved resolved = mappingFor(pid, build, System.getProperty("kraken.mappings"));
        if (resolved == null) {
            return;
        }
        Mapping mapping = resolved.mapping();
        String source = resolved.source();
        mappingSource = source;
        mappingFile = resolved.file();

        GameSession attached = open(pid, build, mapping);
        if (attached == null) {
            return;
        }
        Injector sessionInjector;
        try {
            sessionInjector = injector.createChildInjector(new SessionModule(attached, pid));
        } catch (RuntimeException e) {
            log.log(Level.SEVERE, "Could not create the session injector", e);
            attached.close();
            setState(State.FAILED, "Could not attach to osclient.exe. See the console.");
            return;
        }
        try {
            sessionInjector.getInstance(NativeEventServer.class).connect();
        } catch (RuntimeException e) {
            log.log(Level.SEVERE, "Could not inject the native hook into osclient.exe", e);
            attached.close();
            setState(State.FAILED, "Could not inject the native hook. See the console.");
            return;
        }
        attached.setPollListener(() -> poll(attached));
        attached.setFrameListener(() -> notify(frameListeners, attached, "API frame listener failed"));
        session = attached;
        for (Consumer<Injector> listener : attachListeners) {
            try {
                listener.accept(sessionInjector);
            } catch (RuntimeException e) {
                log.log(Level.WARNING, "API attach listener failed", e);
            }
        }
        log.info("Native API attached (client " + mapping.version() + ", mappings " + source + ")");
        setState(State.ATTACHED, "Attached · client " + mapping.version());
        attached.start();
    }

    /**
     * The mapping to attach with, from {@link #resolve}. When there's none, sets {@link State#UNSUPPORTED}, and unless
     * {@code -Dkraken.mappings} is set or the game is older than the bundled mappings, waits for one to be published
     * ({@link #awaitPublished}).
     *
     * @param pid      the game's process id
     * @param build    the game binary's build
     * @param override the {@code -Dkraken.mappings} folder, or null
     * @return the mapping and where it came from, or null if there is none to attach with (the state says why)
     */
    Resolved mappingFor(long pid, ClientBuild build, String override) {
        try {
            return resolve(build, override);
        } catch (UnsupportedBuildException e) {
            boolean waits = override == null && !e.outdated();
            unsupported(e, waits);
            return waits ? awaitPublished(pid, build) : null;
        } catch (IOException | RuntimeException e) {
            log.log(Level.WARNING, "Could not read the mapping for client " + build.version(), e);
            setState(State.FAILED, "Could not read the client's build or mapping. See the console.");
            return null;
        }
    }

    /**
     * Finds the mapping for a build, in order: with {@code -Dkraken.mappings} set, only that folder's
     * {@code <version>.json}; else the bundled mapping, if it was made from this exe; else the published one. Only
     * that last step uses the network.
     *
     * @param build    the game binary's build
     * @param override the {@code -Dkraken.mappings} folder, or null
     * @return the mapping and where it came from
     * @throws IOException               if a mapping file can't be read
     * @throws UnsupportedBuildException if there is none; it names the versions there are mappings for, and whether
     *                                   the build is older than them
     */
    Resolved resolve(ClientBuild build, String override) throws IOException {
        if (override != null) {
            Path folder = Path.of(override);
            return new Resolved(GameSession.mappingFor(build, folder), override,
                    folder.resolve(build.version() + ".json"));
        }
        Mapping bundled = Mapping.bundled(build.version());
        if (bundled != null && bundled.sha256().equalsIgnoreCase(build.sha256())) {
            return new Resolved(bundled, BUNDLED_MAPPINGS, null);
        }
        Optional<Mapping> published = remote.find(build);
        if (published.isPresent()) {
            return downloaded(build, published.get());
        }
        String reason = bundled == null
                ? "no bundled " + Mapping.RESOURCE_DIR + build.version() + ".json"
                : "the bundled " + build.version() + ".json was made from a different binary (sha256 "
                        + bundled.sha256().substring(0, Math.min(16, bundled.sha256().length())) + ")";
        throw new UnsupportedBuildException(build, reason + ", and none is published for this one",
                Mapping.bundledVersions());
    }

    /**
     * Checks for a published mapping every {@link #recheck} while the game runs, and returns the first one found,
     * setting {@link State#ATTACHING} again.
     *
     * @param pid   the game's process id
     * @param build the game binary's build
     * @return the published mapping, or null once the game has exited or the thread is interrupted
     */
    Resolved awaitPublished(long pid, ClientBuild build) {
        while (true) {
            try {
                Thread.sleep(recheck.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            if (!ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)) {
                return null;
            }
            Optional<Mapping> published;
            try {
                published = remote.find(build);
            } catch (RuntimeException e) {
                log.log(Level.WARNING, "Could not check for a published mapping for client " + build.version(), e);
                continue;
            }
            if (published.isPresent()) {
                setState(State.ATTACHING, attachingDetail(pid));
                return downloaded(build, published.get());
            }
        }
    }

    private Resolved downloaded(ClientBuild build, Mapping mapping) {
        log.info("Using the published mapping for client " + build.version() + " (build "
                + build.sha256().substring(0, Math.min(BUILD_CHARS, build.sha256().length())) + ")");
        return new Resolved(mapping, DOWNLOADED_MAPPINGS, remote.cacheFile(build));
    }

    private static String attachingDetail(long pid) {
        return "Attaching to osclient.exe (pid " + pid + ")…";
    }

    /**
     * Opens the game process, retrying while the client boots (its module may not be loaded yet).
     *
     * @param pid     the game's process id
     * @param build   the game binary's build
     * @param mapping the mapping for that build
     * @return the attached API, or null if attaching failed or was interrupted (the state says why)
     */
    private GameSession open(long pid, ClientBuild build, Mapping mapping) {
        RuntimeException last = null;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            try {
                return GameSession.attach(pid, build, mapping, eventBus);
            } catch (UnsupportedBuildException e) {
                // Retrying won't help: the mapping was made from another binary. Only a -Dkraken.mappings mapping gets
                // here unchecked
                unsupported(e, false);
                return null;
            } catch (RuntimeException e) {
                last = e;
                try {
                    Thread.sleep(RETRY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        log.log(Level.WARNING, "Could not attach the native API to osclient.exe", last);
        setState(State.FAILED, "Could not attach to osclient.exe. See the console.");
        return null;
    }

    /**
     * Reports that there's no usable mapping for the game's build. A game older than the newest mapping is one the
     * Jagex Launcher hasn't updated yet: the exe on disk is started without the launcher, which is what updates it.
     *
     * @param e       why the build is unsupported
     * @param waiting whether the store will be checked again for a published mapping
     */
    private void unsupported(UnsupportedBuildException e, boolean waiting) {
        log.warning(e.getMessage());
        String detail;
        if (e.outdated()) {
            detail = "Client " + e.version() + " is out of date: the mappings are for " + e.supported().getLast()
                    + ". Start the official client from the Jagex Launcher once to update it, then restart Kraken.";
        } else if (waiting) {
            detail = "No mapping for client " + e.version() + " yet. Kraken checks every " + RECHECK.toMinutes()
                    + " minutes and attaches when one is published.";
        } else {
            detail = "No mapping for client " + e.version() + ". Run the updater for it.";
        }
        setState(State.UNSUPPORTED, detail);
    }

    private void poll(GameSession attached) {
        notify(pollListeners, attached, "API poll listener failed");
    }

    private static void notify(List<Consumer<GameSession>> listeners, GameSession attached, String failure) {
        for (Consumer<GameSession> listener : listeners) {
            try {
                listener.accept(attached);
            } catch (RuntimeException e) {
                log.log(Level.WARNING, failure, e);
            }
        }
    }

    private void setState(State state, String detail) {
        this.state = state;
        this.detail = detail;
        SwingUtilities.invokeLater(() -> stateListeners.forEach(Runnable::run));
    }

    /**
     * A mapping found for the game's build.
     *
     * @param mapping the mapping
     * @param source  where it came from, as {@link #getMappingSource()} gives it
     * @param file    the file it was read from, as {@link #getMappingFile()} gives it
     */
    record Resolved(Mapping mapping, String source, Path file) {
    }
}
