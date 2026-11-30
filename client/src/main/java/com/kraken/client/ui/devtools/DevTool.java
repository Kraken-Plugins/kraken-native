package com.kraken.client.ui.devtools;

import com.kraken.api.Client;
import com.kraken.api.GameSession;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.DrawItem;
import com.kraken.client.ui.devtools.view.ToolView;
import com.kraken.client.ui.overlay.OverlayContext;
import lombok.Getter;
import org.kordamp.ikonli.Ikon;

import java.awt.Component;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.swing.*;

/**
 * One tool in the dev tools sidebar. A tool reads the game into an immutable snapshot on the API poll thread
 * ({@link #read}), then shows it over the game, in a popout window ({@link #createView}), or both. It only reads
 * while one of those is showing, so tools that are off cost nothing.
 *
 * <p>Over the game a tool has two ways to draw. What belongs to a place in the scene (a tile's outline, a label on an
 * NPC) it returns as draw list items ({@link #sceneItems}): the native hook places them in every frame of the game,
 * so they stay on what they mark while the camera moves. What belongs to the screen (an info panel, an interface
 * component's outline) it paints itself ({@link #paintOverlay}), with the plugins' overlays, and says so
 * ({@link #paintsScreen}).
 *
 * <p>To add a tool: subclass this, return {@link Support#READY} for the surfaces it has, and list it in
 * {@code DevToolCatalog}.
 *
 * @param <S> the snapshot type. It is handed from the poll thread to the EDT, so it must be immutable.
 */
public abstract class DevTool<S> {

    /** Whether a tool has a given surface (overlay or window). */
    public enum Support {
        /** Not part of this tool. */
        NONE,
        /** Works now. */
        READY,
        /** Coming once the API can read what it needs (see {@link #needs()}); shown disabled. */
        PLANNED
    }

    @Getter
    private final String id;
    @Getter
    private final String name;
    @Getter
    private final Category category;
    @Getter
    private final Ikon icon;
    @Getter
    private final String description;
    private final List<ToolOption> options = new ArrayList<>();

    /**
     * What a tool can reach of the window around it: the game area, and its own overlay switch.
     */
    public interface Host {
        /**
         * The component the game is embedded in, for tools that let the user point at something in the game.
         *
         * @return the game area
         */
        Component gameArea();

        /**
         * Turns the tool's overlay on or off, as its eye in the sidebar does. Call on the EDT.
         *
         * @param on true to show the overlay
         */
        void setOverlay(boolean on);
    }

    // Runtime state, driven by DevToolManager: written on the EDT, read on the poll thread
    private volatile boolean overlayOn;
    private volatile ToolView<S> view;
    private volatile S latest;
    private volatile Host host;
    private boolean running;

    protected DevTool(String id, String name, Category category, Ikon icon, String description) {
        this.id = id;
        this.name = name;
        this.category = category;
        this.icon = icon;
        this.description = description;
    }

    public Support overlaySupport() {
        return Support.NONE;
    }

    public Support windowSupport() {
        return Support.NONE;
    }

    /** What the API still needs before the planned surfaces work, or null. Shown in the sidebar. */
    public String needs() {
        return null;
    }

    public final List<ToolOption> options() {
        return Collections.unmodifiableList(options);
    }

    /** True if neither surface works yet. */
    public final boolean isPlanned() {
        return overlaySupport() != Support.READY && windowSupport() != Support.READY;
    }

    public final boolean isOverlayOn() {
        return overlayOn;
    }

    public final boolean isWindowOpen() {
        return view != null;
    }

    /** Showing somewhere, so it's being read every poll. */
    public final boolean isActive() {
        return (overlayOn && overlaySupport() == Support.READY) || view != null;
    }

    /** Declares an option. Call from the constructor; the order is the order shown in the sidebar. */
    protected final ToolOption option(String key, String label, boolean defaultValue) {
        ToolOption option = new ToolOption(key, label, defaultValue);
        options.add(option);
        return option;
    }

    /**
     * Poll thread: reads what this tool shows, through {@code session.client()}. Return null when there's nothing to
     * show.
     *
     * @param session the attached API
     * @return the snapshot, or null
     */
    protected abstract S read(GameSession session);

    /**
     * Poll thread: what a snapshot draws on the scene, each item tied to a tile, an NPC or a player.
     *
     * @param snapshot the snapshot {@link #read} returned
     * @return the items; empty for a tool that draws nothing on the scene
     */
    protected List<DrawItem> sceneItems(S snapshot) {
        return List.of();
    }

    /**
     * Whether {@link #paintOverlay} draws anything, which has the dev tools' overlay drawn while the tool's overlay
     * is on.
     *
     * @return true for a tool that paints on the screen itself
     */
    public boolean paintsScreen() {
        return false;
    }

    /** Client thread: draws what the latest snapshot shows on the screen itself, in the client's canvas pixels. */
    protected void paintOverlay(S snapshot, OverlayContext overlay) {
    }

    /** EDT: builds the window content. Called each time the window opens. */
    protected ToolView<S> createView() {
        throw new UnsupportedOperationException(name + " has no window");
    }

    /** EDT: the tool started showing while the API is attached. Subscribe to events here. */
    protected void onStart(GameSession session) {
    }

    /** EDT: undo {@link #onStart}. */
    protected void onStop() {
    }

    /**
     * The local player's world tile.
     *
     * @param client the client
     * @return the tile, or null when logged out
     */
    protected static WorldPoint localTile(Client client) {
        Player self = client.getLocalPlayer();
        return self == null ? null : self.getWorldLocation();
    }

    /**
     * The window around the tool, set once the dev tools adopt it.
     *
     * @return the host, or null before the dev tools adopt the tool
     */
    protected final Host host() {
        return host;
    }

    final void setHost(Host host) {
        this.host = host;
    }

    final void setOverlayOn(boolean on) {
        overlayOn = on;
    }

    final JComponent openView() {
        ToolView<S> v = createView();
        S snapshot = latest;
        if (snapshot != null) {
            v.update(snapshot);
        }
        view = v;
        return v.component();
    }

    final void closeView() {
        view = null;
    }

    /** Poll thread: reads a fresh snapshot, returning the EDT work that shows it in the open window (or null). */
    final Runnable refresh(GameSession session) {
        S snapshot = read(session);
        latest = snapshot;
        ToolView<S> v = view;
        if (snapshot == null || v == null) {
            return null;
        }
        return () -> {
            if (view == v) {
                v.update(snapshot);
            }
        };
    }

    /**
     * Poll thread: what the latest snapshot draws on the scene while the tool's overlay is on.
     *
     * @return the items; empty while the overlay is off or nothing was read
     */
    final List<DrawItem> sceneItems() {
        S snapshot = latest;
        return snapshot == null || !overlayOn ? List.of() : sceneItems(snapshot);
    }

    final void paint(OverlayContext overlay) {
        S snapshot = latest;
        if (snapshot != null) {
            paintOverlay(snapshot, overlay);
        }
    }

    final void start(GameSession session) {
        if (!running) {
            running = true;
            onStart(session);
        }
    }

    final void stop() {
        if (running) {
            running = false;
            onStop();
        }
        latest = null;
    }
}
