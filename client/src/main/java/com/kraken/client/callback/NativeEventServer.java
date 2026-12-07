package com.kraken.client.callback;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.kraken.api.GameSession;
import com.kraken.api.internal.draw.DrawHook;
import com.kraken.api.internal.draw.WireDrawList;
import com.kraken.api.internal.draw.WireSprite;
import com.kraken.api.internal.event.NativeEvent;
import com.kraken.api.internal.event.ScriptHook;
import com.kraken.api.internal.invoke.NativeCall;
import com.kraken.api.internal.menu.MenuHook;
import com.kraken.api.internal.menu.WireRule;
import com.kraken.api.internal.render.VisibilityHook;
import com.kraken.api.internal.widget.ComponentHook;
import com.kraken.api.mapping.Mapping;
import com.kraken.client.FrameRates;
import com.kraken.client.input.KeyHook;
import com.kraken.client.input.KeyManager;
import com.kraken.client.ui.overlay.GameSurface;
import lombok.Getter;
import lombok.extern.java.Log;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * The client's end of the native hook. It lives in the session injector, so it exists once the API has attached and
 * the mapping for the running build is known. {@link #connect} injects {@code kraken_hook.dll} into
 * {@code osclient.exe}, hands it, in a handshake, the raise functions to hook for the events in {@link NativeEvents}
 * (their RVAs, ids and capture plans come from the mapping), and waits for it to report its hooks. The DLL sends one
 * message per raise; this parses each into a {@link NativeEvent} and hands it to the API on the client thread with
 * {@link GameSession#onNative}, where the matching tracker reads and posts the {@code com.kraken.api.events} event.
 *
 * <p>This is the one place the client writes to the game process, and the client doesn't run without it: a DLL that
 * can't be found or injected, doesn't connect, or can't set up one of its features fails {@link #connect}, and the
 * attach with it. The DLL ships in the jar (staged there by the {@code buildNativeHook} Gradle task) and is extracted
 * to a temporary file before injection, since {@code LoadLibraryA} needs a path on disk; {@code -Dkraken.hook.dll}
 * points at a DLL on disk instead.
 *
 * <p>The same connection carries everything else the hook does. The handshake names the per-frame step the DLL runs
 * calls in, the present it draws the overlay in and the GL device's frame queue ({@link NativeProtocol#frameLayout}),
 * the script runtime ({@link NativeProtocol#scriptLayout}), the minimenu ({@link NativeProtocol#menuLayout}), the
 * game window's procedure ({@link NativeProtocol#keyLayout}), where the entities and their visibility flags are
 * ({@link NativeProtocol#visibilityLayout}), the interface store's layout ({@link NativeProtocol#componentLayout}) and
 * the scene and camera the draw list is placed with ({@link NativeProtocol#drawLayout}). Once the DLL reports its
 * hooks, on every connection:
 * <ul>
 *   <li>the API's highlights and actions get a {@link com.kraken.api.internal.invoke.NativeInvoker} that sends their
 *       calls here;
 *   <li>{@link GameSurface} hands the DLL overlay frames, and the DLL's requests for them go to
 *       {@link GameSurface#drawRequested}, which paces the overlay to the game's frames;
 *   <li>the API gets a {@link ScriptHook} that tells the DLL which script events to send, and each one it sends goes
 *       to {@link GameSession#onScript};
 *   <li>the API's menu edits get a {@link MenuHook}, and the clicks and expiries the DLL reports go to
 *       {@link GameSession#onMenuClick} and {@link GameSession#onMenuExpired};
 *   <li>the {@link KeyManager} gets a {@link KeyHook} for its remapping, and the DLL's key reports go back to it;
 *   <li>the API's entity visibility gets a {@link VisibilityHook}, the widget setters' writes a {@link ComponentHook}
 *       and the draw list a {@link DrawHook};
 *   <li>the game's frame rate goes to {@link FrameRates}, and the frame cap from there to the DLL.
 * </ul>
 * The DLL connects again after a dropped socket, and is handed all of it again.
 *
 * <p>Nothing here is hard-coded per client build: every RVA, event id and capture plan comes from the mapping and is
 * handed to the DLL in the handshake. See {@code docs/developer/native-hook.md}.
 */
@Log(topic = "kraken")
@Singleton
public final class NativeEventServer {

    /**
     * What the connected DLL reported installing after the handshake.
     *
     * @param installed the hooks it installed
     * @param requested the hooks the handshake asked for
     * @param protocol  the protocol version it speaks
     * @param missing   the features it couldn't set up, by name ({@link NativeProtocol#featureNames}); empty for a
     *                  hook that does everything the client needs
     */
    public record Report(long installed, long requested, long protocol, List<String> missing) {

        /**
         * Whether the DLL set up everything the client works through.
         *
         * @return true if every requested hook installed and no feature is missing
         */
        boolean complete() {
            return installed == requested && missing.isEmpty();
        }
    }

    private static final String DLL_PROP = "kraken.hook.dll";
    private static final String STEP_PROP = "kraken.hook.projectileStep";

    /**
     * Synthetic ids for the function hooks, which carry no {@code osrs.Events} id; kept clear of the real ids.
     */
    private static final int FUNCTION_ID_BASE = 1000;

    /**
     * How long Kraken waits on exit for the DLL to run the calls it sent last (the plugins turning their highlights
     * off), since the DLL drops queued calls when the connection closes.
     */
    private static final long EXIT_FLUSH_MS = 1000;

    /**
     * How long {@link #connect} waits for the injected DLL to connect back and report its hooks.
     */
    private static final long CONNECT_TIMEOUT_MS = 15_000;

    private final GameSession session;
    private final Mapping mapping;
    private final long pid;
    private final GameSurface surface;
    private final FrameRates frameRates;
    private final KeyManager keyManager;
    private final List<Tap> taps = new CopyOnWriteArrayList<>();
    private final AtomicInteger batches = new AtomicInteger();

    /**
     * The batch last sent and the last one the DLL reported run, for the exit flush. Guarded by {@code this}.
     */
    private int lastSent;
    private int lastDone;
    private volatile Connection connection;

    /**
     * What the connected DLL reported installing; null while it is connecting again after a dropped socket.
     */
    @Getter
    private volatile Report report;

    /**
     * Creates the server for the attached game.
     *
     * @param session the attached API, which the hook's events are handed to
     * @param mapping the attached build's mapping, which says what to hook
     * @param pid     the {@code osclient.exe} process id to inject into
     * @param surface    the overlay surface, handed to the DLL once it draws
     * @param frameRates where the game's frame rate goes, and the frame cap comes from
     * @param keyManager the key manager, handed the DLL's key remapping
     */
    @Inject
    NativeEventServer(GameSession session, Mapping mapping, @Named("pid") long pid, GameSurface surface,
                      FrameRates frameRates, KeyManager keyManager) {
        this.session = session;
        this.mapping = mapping;
        this.pid = pid;
        this.surface = surface;
        this.frameRates = frameRates;
        this.keyManager = keyManager;
        frameRates.addFrameLimitListener(this::sendFrameLimit);
    }

    /**
     * A read-only listener for raw native messages, one kind or all, run on the reader thread.
     *
     * @param name     the event name to tap, or null for every native message
     * @param consumer the listener
     */
    private record Tap(String name, Consumer<NativeEvent> consumer) {
    }

    /**
     * Taps the raw native messages for diagnostics (the Event log dev tool). The listener runs on the reader thread
     * and must hand any UI work to its own thread; nothing the API delivers to plugins goes through it.
     *
     * @param name     the event name to tap, or null for every native message
     * @param consumer the listener
     */
    public void onEvent(String name, Consumer<NativeEvent> consumer) {
        taps.add(new Tap(name, consumer));
    }

    /**
     * Injects the hook and waits for it to report its hooks: finds the DLL, starts the loopback server on a port of
     * its own, publishes that port for the game ({@link HookPort}), injects the DLL into the game and waits for its
     * connection. The client calls this once as the API attaches, before anything that works through the hook starts.
     *
     * @throws RuntimeException if the mapping lacks a hook site, or the DLL can't be found or injected, doesn't connect
     *                          in time, or doesn't install every hook and feature. The server, the published port and
     *                          the connection are closed by then; a DLL that was injected stays loaded in the game
     */
    public void connect() {
        Path dll = locateDll();
        Build build = build();
        NativeProtocol.Drawing drawing = new NativeProtocol.Drawing(mapping.global("client"),
                mapping.function("appUpdate"), mapping.function("present"));
        byte[] handshake = NativeProtocol.handshake(build.slots, drawing, NativeProtocol.scriptLayout(mapping),
                NativeProtocol.menuLayout(mapping), NativeProtocol.keyLayout(mapping),
                NativeProtocol.visibilityLayout(mapping), NativeProtocol.componentLayout(mapping),
                NativeProtocol.frameLayout(mapping), NativeProtocol.drawLayout(mapping));
        ServerSocket server = listen();
        HookPort port;
        try {
            port = HookPort.publish(pid, server.getLocalPort());
        } catch (RuntimeException e) {
            closeQuietly(server);
            throw e;
        }
        try {
            Thread serverThread = new Thread(() -> serve(server, port, handshake, build.idToName),
                    "kraken-hook-server");
            serverThread.setDaemon(true);
            serverThread.start();

            log.info("Injecting the native event hook into pid " + pid + " (" + build.slots.size() + " slots for client "
                    + mapping.version() + ", port " + server.getLocalPort() + ")");
            CallbackInjector.inject((int) pid, dll);
            Report connected = awaitReport();
            if (connected.installed() != connected.requested()) {
                throw new IllegalStateException("kraken_hook.dll installed " + connected.installed() + " of "
                        + connected.requested() + " requested hooks for client " + mapping.version());
            }
            if (!connected.missing().isEmpty()) {
                throw new IllegalStateException("kraken_hook.dll couldn't set up " + String.join(", ",
                        connected.missing()) + ": mapping " + mapping.version() + " lacks what they need");
            }
        } catch (RuntimeException e) {
            closeQuietly(server);
            port.close();
            Connection open = connection;
            if (open != null) {
                open.close();
            }
            throw e;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(this::flushOnExit, "kraken-hook-flush"));
    }

    /**
     * Opens the loopback server the injected DLL connects back to, on a free port the system picks, so each Kraken
     * listens on a port of its own.
     *
     * @return the bound server socket
     * @throws UncheckedIOException if no port can be bound
     */
    static ServerSocket listen() {
        ServerSocket server = null;
        try {
            server = new ServerSocket();
            server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            return server;
        } catch (IOException e) {
            closeQuietly(server);
            throw new UncheckedIOException("Could not listen for the native hook on a loopback port", e);
        }
    }

    /**
     * Waits for the DLL's report on its first connection.
     *
     * @return the report
     * @throws IllegalStateException if none comes within {@link #CONNECT_TIMEOUT_MS}
     */
    private synchronized Report awaitReport() {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CONNECT_TIMEOUT_MS);
        Report reported;
        while ((reported = report) == null) {
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                throw new IllegalStateException("kraken_hook.dll didn't connect within "
                        + TimeUnit.MILLISECONDS.toSeconds(CONNECT_TIMEOUT_MS) + " seconds of being injected");
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted waiting for kraken_hook.dll to connect", e);
            }
        }
        return reported;
    }

    /**
     * Finds the DLL to inject: the file {@code -Dkraken.hook.dll} names, else the one bundled in the jar, copied out
     * to a temporary file so it can be injected. That file is marked for deletion on exit; the game process keeps it
     * mapped while the hook lives, so the delete is best-effort.
     *
     * @return the absolute path to the DLL on disk
     * @throws IllegalStateException if the named file doesn't exist, or the DLL isn't bundled
     * @throws UncheckedIOException  if the bundled DLL can't be copied out
     */
    private static Path locateDll() {
        String override = System.getProperty(DLL_PROP);
        if (override != null && !override.isBlank()) {
            Path dll = Path.of(override).toAbsolutePath();
            if (!Files.isRegularFile(dll)) {
                throw new IllegalStateException(DLL_PROP + " names " + dll + ", which doesn't exist");
            }
            log.info("Native event hook: injecting " + dll + " (" + DLL_PROP + ")");
            return dll;
        }
        try (InputStream in = NativeEventServer.class.getResourceAsStream("/native/kraken_hook.dll")) {
            if (in == null) {
                throw new IllegalStateException("kraken_hook.dll isn't on the classpath; build and bundle it with "
                        + "./gradlew :client:buildNativeHook");
            }
            Path dll = Files.createTempFile("kraken_hook", ".dll");
            dll.toFile().deleteOnExit();
            Files.copy(in, dll, StandardCopyOption.REPLACE_EXISTING);
            return dll.toAbsolutePath();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not extract kraken_hook.dll from the classpath", e);
        }
    }

    /**
     * The slot table and the id-to-name map built from one mapping.
     *
     * @param slots    the hooks to install
     * @param idToName an event id to its name, for both the real {@code enums.events} ids and the function hooks
     */
    private record Build(List<NativeProtocol.Slot> slots, Map<Integer, String> idToName) {}

    /**
     * Builds the slot table and id-to-name map from the mapping: a slot per distinct raiser of each wanted event in
     * {@link NativeEvents}, plus the function hooks.
     *
     * @return the slots and the id-to-name map
     * @throws RuntimeException if the mapping lacks the raise site of a wanted event or a wanted function
     */
    private Build build() {
        List<NativeProtocol.Slot> slots = new ArrayList<>();
        Map<Long, Integer> byFn = new HashMap<>();
        Map<Integer, String> idToName = new HashMap<>();
        mapping.enumTable("events").forEach((name, id) -> idToName.put(id, name));

        for (Map.Entry<String, List<NativeProtocol.Plan>> entry : NativeEvents.LUA.entrySet()) {
            String name = entry.getKey();
            List<Mapping.EventHook> hooks = mapping.eventHooks(name);
            if (hooks.isEmpty()) {
                throw new IllegalStateException("Mapping " + mapping.version() + " has no raise site for " + name);
            }
            for (Mapping.EventHook hook : hooks) {
                int fixedId = hook.idFixed() ? hook.id() : -1;
                int idArg = hook.idFixed() ? 0 : hook.idArg();
                addSlot(slots, byFn, hook.fn(), fixedId, idArg, hook.args(), entry.getValue());
            }
        }

        List<String> functions = new ArrayList<>(NativeEvents.FUNCTIONS.keySet());
        if (Boolean.getBoolean(STEP_PROP)) {
            functions.add(NativeEvent.PROJECTILE_STEP);
        }
        int syntheticId = FUNCTION_ID_BASE;
        for (String name : functions) {
            int id = syntheticId++;
            idToName.put(id, name);
            addSlot(slots, byFn, mapping.function(name), id, 0, 4,
                    NativeEvents.FUNCTIONS.getOrDefault(name, List.of()));
        }
        return new Build(slots, idToName);
    }

    /**
     * Adds a slot for a raiser, or folds it into an existing one when a raiser is shared (the DLL hooks each distinct
     * function once). Shared raisers in the wanted set agree on their id configuration and plan; the longer plan and
     * larger argument count win.
     *
     * @param slots   the slots so far
     * @param byFn    raiser RVA to its slot index
     * @param fn      the raiser's RVA
     * @param fixedId the fixed event id, or -1 to read it from {@code idArg}
     * @param idArg   the argument register holding the id when {@code fixedId} is -1
     * @param args    the argument registers to forward
     * @param plan    the capture plan
     */
    private static void addSlot(List<NativeProtocol.Slot> slots, Map<Long, Integer> byFn, long fn, int fixedId,
                                int idArg, int args, List<NativeProtocol.Plan> plan) {
        Integer index = byFn.get(fn);
        if (index != null) {
            NativeProtocol.Slot existing = slots.get(index);
            List<NativeProtocol.Plan> mergedPlan = existing.plan().size() >= plan.size() ? existing.plan() : plan;
            int mergedArgs = Math.max(existing.args(), args);
            slots.set(index, new NativeProtocol.Slot(fn, existing.fixedId(), existing.idArg(), mergedArgs, mergedPlan));
            return;
        }
        byFn.put(fn, slots.size());
        slots.add(new NativeProtocol.Slot(fn, fixedId, idArg, args, plan));
    }

    /**
     * Accepts the DLL's connections, sends the handshake on each and reads its messages until it disconnects, then
     * waits to accept the next (the DLL reconnects after a dropped socket), until the server socket is closed. The
     * published port stays up as long as the server, so the DLL can find it again after a dropped socket.
     *
     * @param server    the already-bound loopback server socket
     * @param port      the server's port, published for the DLL; closed with the server
     * @param handshake the handshake bytes to send on each connection
     * @param idToName  an event id to its name
     */
    private void serve(ServerSocket server, HookPort port, byte[] handshake, Map<Integer, String> idToName) {
        try (ServerSocket toClose = server; HookPort published = port) {
            while (!server.isClosed()) {
                try (Socket socket = server.accept();
                     InputStream in = socket.getInputStream()) {
                    socket.setTcpNoDelay(true);
                    Connection open = new Connection(socket);
                    open.send(handshake);
                    connection = open;
                    if (server.isClosed()) {
                        // connect() gave up as this connection came in, and may have missed it
                        continue;
                    }
                    log.info("Native event hook connected from " + socket.getRemoteSocketAddress());
                    read(new DataInputStream(in), idToName, open);
                    log.info("Native event hook disconnected; it connects again within a second.");
                } catch (IOException e) {
                    log.log(Level.FINE, "Native event hook connection ended", e);
                } catch (RuntimeException e) {
                    // A malformed message shouldn't take the accept loop down; drop the connection and wait for the
                    // DLL to reconnect
                    log.log(Level.WARNING, "Native event hook connection failed", e);
                } finally {
                    connection = null;
                    frameRates.gameDisconnected();
                    session.setNativeInvoker(null);
                    session.setScriptHook(null);
                    session.setMenuHook(null);
                    session.setVisibilityHook(null);
                    session.setDrawHook(null);
                    session.setComponentHook(null);
                    keyManager.setKeyHook(null);
                    surface.disconnected();
                    report = null;
                    synchronized (this) {
                        notifyAll();
                    }
                }
            }
        } catch (IOException e) {
            log.log(Level.WARNING, "Native event hook server error", e);
        }
    }

    /**
     * Reads framed messages from one connection, parses each and hands it to the API and the taps, until EOF. Script
     * events, menu clicks and expiries and key reports go where they belong; the DLL's status messages (the other
     * reserved negative ids) set up the drawing instead.
     *
     * @param in       the connection's input
     * @param idToName an event id to its name
     * @param open     the connection, for the drawing's commands
     * @throws IOException if the connection breaks
     */
    private void read(DataInputStream in, Map<Integer, String> idToName, Connection open) throws IOException {
        long expectedSeq = -1;
        for (int len = readLength(in); len >= 0; len = readLength(in)) {
            byte[] body = new byte[len];
            in.readFully(body);
            int id = NativeProtocol.eventId(body);
            if (id < 0 && !ringReserved(id)) {
                // Status messages skip the DLL's ring and take no sequence number, so only ring messages are checked
                status(NativeProtocol.parse(body, idToName::get), open);
                continue;
            }
            long seq = NativeProtocol.seq(body);
            if (expectedSeq >= 0 && seq != expectedSeq) {
                log.fine("Native event hook: " + (seq - expectedSeq) + " message(s) dropped before seq " + seq);
            }
            expectedSeq = seq + 1;
            if (id == NativeProtocol.SCRIPT_EVENT_ID) {
                session.onScript(NativeProtocol.parseScript(body));
                continue;
            }
            NativeEvent event = NativeProtocol.parse(body, idToName::get);
            if (id == NativeProtocol.MENU_CLICK_EVENT_ID) {
                session.onMenuClick(NativeProtocol.parseMenuClick(event));
                continue;
            }
            if (id == NativeProtocol.MENU_EXPIRED_EVENT_ID) {
                session.onMenuExpired((int) event.reg(NativeEvent.RCX));
                continue;
            }
            if (id == NativeProtocol.KEY_EVENT_ID) {
                keyManager.onKeyReport(NativeProtocol.parseKey(event));
                continue;
            }
            session.onNative(event);
            for (Tap tap : taps) {
                if (tap.name() == null || tap.name().equals(event.name())) {
                    deliver(tap, event);
                }
            }
        }
    }

    /**
     * Whether a reserved id's messages go through the DLL's ring, in sequence with the raises, rather than straight
     * from the writer thread.
     *
     * @param id the reserved id
     * @return true for script events, menu clicks and expiries and key reports
     */
    private static boolean ringReserved(int id) {
        return id == NativeProtocol.SCRIPT_EVENT_ID || id == NativeProtocol.MENU_CLICK_EVENT_ID
                || id == NativeProtocol.MENU_EXPIRED_EVENT_ID || id == NativeProtocol.KEY_EVENT_ID;
    }

    /**
     * Acts on one of the DLL's status messages: the hooks and features after the handshake, the framebuffer for the
     * overlay, each frame the game presents while the overlay is drawn, the result of a batch of calls, and the game's
     * frame rate.
     *
     * @param event the status message
     * @param open  the connection it came on
     */
    private void status(NativeEvent event, Connection open) {
        switch (event.id()) {
            case NativeProtocol.STATUS_EVENT_ID -> {
                Report reported = new Report(event.reg(NativeEvent.RCX), event.reg(NativeEvent.RDX),
                        event.reg(NativeEvent.R9), NativeProtocol.featureNames(~event.reg(NativeEvent.R8)));
                log.info("Native event hook installed " + reported.installed() + " of " + reported.requested()
                        + " requested hooks (protocol " + reported.protocol() + ")"
                        + (reported.missing().isEmpty() ? "." : ", without " + String.join(", ", reported.missing())
                        + "."));
                if (reported.complete()) {
                    session.setNativeInvoker(batch -> sendCalls(open, batch));
                    session.setScriptHook(scriptHook(open));
                    session.setMenuHook(menuHook(open));
                    keyManager.setKeyHook(keyHook(open));
                    session.setVisibilityHook(rules -> send(open, NativeProtocol.visibility(rules)));
                    session.setComponentHook(ops -> send(open, NativeProtocol.components(ops)));
                    session.setDrawHook(drawHook(open));
                    surface.connected(surfaceLink(open), pid);
                    // The DLL starts each connection uncapped
                    sendFrameLimit(frameRates.getFrameLimit());
                }
                synchronized (this) {
                    report = reported;
                    notifyAll();
                }
            }
            case NativeProtocol.DRAW_EVENT_ID -> surface.drawRequested(event.reg(NativeEvent.RCX),
                    event.reg(NativeEvent.RDX) != 0);
            case NativeProtocol.FPS_EVENT_ID -> frameRates.gameFrames(event.reg(NativeEvent.RCX),
                    event.reg(NativeEvent.RDX));
            case NativeProtocol.FRAME_EVENT_ID -> {
                int width = (int) event.reg(NativeEvent.RCX);
                int height = (int) event.reg(NativeEvent.RDX);
                long version = event.reg(NativeEvent.R8);
                log.fine("Native event hook: framebuffer " + width + "x" + height + ", GL " + (version >>> 16) + "."
                        + (version & 0xffff) + ", drawing surface " + event.reg(NativeEvent.R9));
                surface.frame(width, height, (int) version);
            }
            case NativeProtocol.CALLS_DONE_EVENT_ID -> {
                int batch = (int) event.reg(NativeEvent.RCX);
                long failed = event.reg(NativeEvent.R8);
                if (failed != 0) {
                    log.warning("Native event hook: " + failed + " of the calls in batch " + batch
                            + " faulted or were skipped (" + event.reg(NativeEvent.RDX) + " ran)");
                }
                synchronized (this) {
                    lastDone = batch;
                    notifyAll();
                }
            }
            default -> log.fine("Native event hook: unknown status " + event.id());
        }
    }

    /**
     * Sends a batch of calls on a connection.
     *
     * @param open  the connection
     * @param calls the calls
     * @throws UncheckedIOException if the connection broke
     */
    private void sendCalls(Connection open, List<NativeCall> calls) {
        int batch = batches.incrementAndGet();
        try {
            open.send(NativeProtocol.calls(batch, calls));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        synchronized (this) {
            lastSent = batch;
        }
    }

    /**
     * The draw list's connection to the DLL: sprites go out as one or more DRAW_SPRITES commands, the items as one
     * DRAW_LIST.
     *
     * @param open the connection
     * @return the hook
     */
    private static DrawHook drawHook(Connection open) {
        return new DrawHook() {
            @Override
            public void sprites(List<WireSprite> sprites) {
                for (byte[] command : NativeProtocol.drawSprites(sprites)) {
                    send(open, command);
                }
            }

            @Override
            public void list(WireDrawList list) {
                send(open, NativeProtocol.drawList(list));
            }
        };
    }

    /**
     * Sends one command frame on a connection.
     *
     * @param open  the connection
     * @param frame the framed command
     * @throws UncheckedIOException if the connection broke
     */
    private static void send(Connection open, byte[] frame) {
        try {
            open.send(frame);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The overlay surface's link to the DLL on a connection: the surface to draw, frame sync and frames done.
     *
     * @param open the connection
     * @return the link
     */
    private static GameSurface.Link surfaceLink(Connection open) {
        return new GameSurface.Link() {
            @Override
            public void show(int generation, String name) {
                sendSurface(open, generation, name);
            }

            @Override
            public void sync(boolean on) {
                send(open, NativeProtocol.frameSync(on));
            }

            @Override
            public void done(long frame) {
                send(open, NativeProtocol.frameDone(frame));
            }
        };
    }

    /**
     * Tells the DLL which overlay surface to draw.
     *
     * @param open       the connection
     * @param generation the surface's generation
     * @param name       its file mapping's name
     * @throws UncheckedIOException if the connection broke
     */
    private static void sendSurface(Connection open, int generation, String name) {
        try {
            open.send(NativeProtocol.surface(generation, name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The switch the API turns the DLL's script events on and off with, over one connection.
     *
     * @param open the connection
     * @return the hook; it throws {@link UncheckedIOException} if the connection broke
     */
    private static ScriptHook scriptHook(Connection open) {
        return (pre, post, roots) -> {
            try {
                open.send(NativeProtocol.scriptCapture(pre, post, roots));
                log.fine("Native event hook: script events " + (pre ? "on start" : "") + (pre && post ? " and " : "")
                        + (post ? "on return" : "") + (pre || post ? "" : "off")
                        + (roots.length > 0 ? ", root scripts " + Arrays.toString(roots) : ""));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    /**
     * The sender the API's menu edits push their rules through, over one connection.
     *
     * @param open the connection
     * @return the hook; it throws {@link UncheckedIOException} if the connection broke
     */
    private static MenuHook menuHook(Connection open) {
        return new MenuHook() {
            @Override
            public void replace(List<WireRule> rules) {
                write(NativeProtocol.menuRules(NativeProtocol.MENU_REPLACE, rules));
            }

            @Override
            public void upsert(List<WireRule> rules) {
                write(NativeProtocol.menuRules(NativeProtocol.MENU_UPSERT, rules));
            }

            @Override
            public void remove(int[] ids) {
                write(NativeProtocol.menuRemove(ids));
            }

            private void write(byte[] frame) {
                try {
                    open.send(frame);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
    }

    /**
     * The sender the key manager pushes its remapping through, over one connection.
     *
     * @param open the connection
     * @return the hook; it throws {@link UncheckedIOException} if the connection broke
     */
    private static KeyHook keyHook(Connection open) {
        return new KeyHook() {
            @Override
            public void table(List<Mode> modes) {
                write(NativeProtocol.keysTable(modes));
            }

            @Override
            public void mode(int mode) {
                write(NativeProtocol.keysMode(mode));
            }

            @Override
            public void report(boolean on) {
                write(NativeProtocol.keysReport(on));
            }

            private void write(byte[] frame) {
                try {
                    open.send(frame);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
    }

    /**
     * Tells the DLL the frame rate to hold the game to, if it is connected.
     *
     * @param fps frames a second, or 0 for no cap
     */
    private void sendFrameLimit(int fps) {
        Connection open = connection;
        if (open == null) {
            return;
        }
        try {
            open.send(NativeProtocol.frameLimit(fps));
            log.fine("Native event hook: frame cap " + (fps > 0 ? fps + " fps" : "off"));
        } catch (IOException e) {
            log.log(Level.FINE, "Native event hook: could not send the frame cap", e);
        }
    }

    /**
     * Waits, as Kraken exits, for the DLL to run the calls sent last: the plugins turn their highlights off as they
     * stop, and the DLL drops calls still queued when the connection closes. The client runs it as an exit task, after
     * the plugins stop and before the shutdown hooks close the game; a shutdown hook runs it too, for exits that skip
     * the exit handler. Returns at once when no call is outstanding, and after one second at most.
     */
    public void flushOnExit() {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(EXIT_FLUSH_MS);
        synchronized (this) {
            while (connection != null && lastDone - lastSent < 0) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    log.fine("Native event hook: exiting before the last calls ran");
                    return;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(this, left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * One connection's output. Writes are whole frames, from whichever thread sends (the handshake, highlights from
     * plugins, the overlay surface), so they never interleave.
     */
    private static final class Connection {

        private final Socket socket;
        private final OutputStream out;

        Connection(Socket socket) throws IOException {
            this.socket = socket;
            this.out = socket.getOutputStream();
        }

        synchronized void send(byte[] frame) throws IOException {
            out.write(frame);
            out.flush();
        }

        /**
         * Closes the socket, which ends the read of its messages.
         */
        void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // the socket is going away either way
            }
        }
    }

    private void deliver(Tap tap, NativeEvent event) {
        try {
            tap.consumer().accept(event);
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "Native event tap failed", e);
        }
    }

    /**
     * Reads a message's 4-byte little-endian length frame.
     *
     * @param in the connection's input
     * @return the body length, or -1 at end of stream
     * @throws IOException if the connection breaks mid-frame
     */
    private static int readLength(DataInputStream in) throws IOException {
        byte[] frame = new byte[4];
        int read = 0;
        while (read < frame.length) {
            int n = in.read(frame, read, frame.length - read);
            if (n < 0) {
                return -1;
            }
            read += n;
        }
        return ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    private static void closeQuietly(ServerSocket server) {
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
                // nothing useful to do if closing the idle server fails
            }
        }
    }
}
