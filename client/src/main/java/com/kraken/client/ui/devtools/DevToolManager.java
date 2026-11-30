package com.kraken.client.ui.devtools;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.kraken.api.GameSession;
import com.kraken.api.draw.DrawItem;
import com.kraken.api.draw.DrawLayer;
import com.kraken.client.GameView;
import com.kraken.client.ProcessAttacher;
import com.kraken.client.ui.devtools.DevTool.Support;
import com.kraken.client.ui.devtools.tools.DevToolCatalog;
import com.kraken.client.ui.devtools.view.ToolWindow;
import com.kraken.client.ui.overlay.Overlay;
import com.kraken.client.ui.overlay.OverlayContext;
import com.kraken.client.ui.overlay.OverlayLayer;
import com.kraken.client.ui.overlay.OverlayManager;
import lombok.Getter;
import lombok.extern.java.Log;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.prefs.Preferences;
import javax.swing.*;

/**
 * Runs the dev tools: which overlays are on and which windows are open (remembered between sessions), reading each
 * showing tool once per API poll, and drawing them over the game or into their windows. State changes happen on the
 * EDT; reads happen on the API poll thread.
 *
 * <p>What the tools draw on the scene goes to a draw list layer after each poll, so the native hook places it in
 * every frame of the game. What they paint on the screen itself is an {@link Overlay} drawn with the plugins', added
 * only while a tool that paints the screen has its overlay on.
 */
@Log(topic = "kraken")
@Singleton
public final class DevToolManager {
    private final ProcessAttacher attacher;
    private final OverlayManager overlays;
    private final GameView view;
    private final Overlay screenOverlay = new ScreenOverlay();
    @Getter
    private final List<DevTool<?>> tools = DevToolCatalog.create();
    @Getter
    private final Preferences prefs = Preferences.userNodeForPackage(DevToolManager.class);
    private final List<Runnable> listeners = new ArrayList<>();
    private final Map<DevTool<?>, ToolWindow> windows = new HashMap<>();
    private final Set<DevTool<?>> failing = ConcurrentHashMap.newKeySet();

    /**
     * The draw list layer of the attached game, and the game it belongs to. Poll thread only.
     */
    private DrawLayer drawLayer;
    private GameSession layerSession;

    /**
     * What the tools paint on the screen itself: placed at the canvas's top-left corner rather than at an anchor, so
     * it draws over the whole canvas, above the plugins' overlays. It marks the screen, not the scene, so it isn't
     * one of the overlays the game waits for.
     */
    private final class ScreenOverlay extends Overlay {

        ScreenOverlay() {
            setPreferredLocation(new Point(0, 0));
            setLayer(OverlayLayer.ALWAYS_ON_TOP);
            setMovable(false);
        }

        @Override
        public Dimension render(Graphics2D graphics) {
            Rectangle canvas = graphics.getClipBounds();
            paintOverlays(new OverlayContext(graphics, canvas.width, canvas.height));
            return null;
        }

        @Override
        public String getName() {
            return "DevTools";
        }
    }

    @Inject
    DevToolManager(ProcessAttacher attacher, OverlayManager overlays, GameView view) {
        this.attacher = attacher;
        this.overlays = overlays;
        this.view = view;
        for (DevTool<?> tool : tools) {
            tool.setHost(host(tool));
            tool.setOverlayOn(tool.overlaySupport() == Support.READY && prefs.getBoolean(overlayKey(tool), false));
            for (ToolOption option : tool.options()) {
                option.setOn(prefs.getBoolean(optionKey(tool, option), option.isDefaultValue()));
            }
        }
        attacher.addPollListener(this::poll);
        attacher.addStateListener(this::attachStateChanged);
    }

    /** Runs {@code listener} on the EDT after any tool's overlay, window or option changes. */
    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void setOverlay(DevTool<?> tool, boolean on) {
        if (on && tool.overlaySupport() != Support.READY || on == tool.isOverlayOn()) {
            return;
        }
        tool.setOverlayOn(on);
        prefs.putBoolean(overlayKey(tool), on);
        changed(tool);
    }

    /** Opens the tool's window (or brings it to the front), or closes it. */
    public void setWindowOpen(DevTool<?> tool, boolean open) {
        ToolWindow window = windows.get(tool);
        if (open && window != null) {
            window.toFront();
            return;
        }
        if (open == (window != null) || open && tool.windowSupport() != Support.READY) {
            return;
        }
        if (open) {
            window = new ToolWindow(SwingUtilities.getWindowAncestor(view), tool.getName(), tool.openView(), prefs,
                    "window." + tool.getId(), windows.size(), () -> setWindowOpen(tool, false));
            windows.put(tool, window);
            window.setVisible(true);
        } else {
            windows.remove(tool);
            tool.closeView();
            window.close();
        }
        changed(tool);
    }

    public void setOption(DevTool<?> tool, ToolOption option, boolean on) {
        option.setOn(on);
        prefs.putBoolean(optionKey(tool, option), on);
        listeners.forEach(Runnable::run);
    }

    public boolean anyActive() {
        return tools.stream().anyMatch(DevTool::isActive);
    }

    /** Turns every overlay off and closes every tool window. */
    public void turnAllOff() {
        for (DevTool<?> tool : tools) {
            setOverlay(tool, false);
            setWindowOpen(tool, false);
        }
    }

    private void changed(DevTool<?> tool) {
        updateLifecycle(tool);
        showScreenOverlay();
        listeners.forEach(Runnable::run);
    }

    private void attachStateChanged() {
        tools.forEach(this::updateLifecycle);
        showScreenOverlay();
    }

    /**
     * Adds the screen overlay while the API is attached and a tool that paints the screen has its overlay on, and
     * removes it otherwise, so the overlay renderer draws nothing for the dev tools while they show nothing. EDT.
     */
    private void showScreenOverlay() {
        boolean wanted = attacher.isAttached() && tools.stream().anyMatch(
                t -> t.isOverlayOn() && t.overlaySupport() == Support.READY && t.paintsScreen());
        if (wanted) {
            overlays.add(screenOverlay);
        } else {
            overlays.remove(screenOverlay);
        }
    }

    /** Starts a tool when it begins showing with the API attached, and stops it otherwise. */
    private void updateLifecycle(DevTool<?> tool) {
        GameSession session = attacher.attached();
        if (tool.isActive() && session != null) {
            tool.start(session);
        } else {
            tool.stop();
        }
    }

    /**
     * Poll thread: refreshes every showing tool, hands the results to the EDT in one go, and sends what the tools
     * draw on the scene on its way.
     */
    private void poll(GameSession session) {
        List<Runnable> updates = new ArrayList<>();
        List<DrawItem> items = new ArrayList<>();
        for (DevTool<?> tool : tools) {
            if (!tool.isActive()) {
                continue;
            }
            try {
                Runnable update = tool.refresh(session);
                if (update != null) {
                    updates.add(update);
                }
                failing.remove(tool);
            } catch (RuntimeException e) {
                if (failing.add(tool)) {
                    log.log(Level.WARNING, "Dev tool '" + tool.getName() + "' failed to read the game", e);
                }
            }
            try {
                items.addAll(tool.sceneItems());
            } catch (RuntimeException e) {
                if (failing.add(tool)) {
                    log.log(Level.WARNING, "Dev tool '" + tool.getName() + "' failed to mark the scene", e);
                }
            }
        }
        if (!updates.isEmpty()) {
            SwingUtilities.invokeLater(() -> updates.forEach(Runnable::run));
        }
        if (layerSession != session) {
            if (drawLayer != null) {
                drawLayer.close();
            }
            drawLayer = session.client().getDrawList().createLayer();
            layerSession = session;
        }
        drawLayer.set(items);
    }

    /**
     * Paints what the tools with their overlay on draw on the screen itself. Client thread.
     *
     * @param context the frame, in canvas pixels
     */
    private void paintOverlays(OverlayContext context) {
        for (DevTool<?> tool : tools) {
            if (tool.isOverlayOn() && tool.overlaySupport() == Support.READY) {
                try {
                    tool.paint(context);
                } catch (RuntimeException e) {
                    if (failing.add(tool)) {
                        log.log(Level.WARNING, "Dev tool '" + tool.getName() + "' failed to draw its overlay", e);
                    }
                }
            }
        }
    }

    /**
     * What a tool reaches of the window through {@link DevTool#host()}.
     *
     * @param tool the tool
     * @return its host
     */
    private DevTool.Host host(DevTool<?> tool) {
        return new DevTool.Host() {
            @Override
            public Component gameArea() {
                return view;
            }

            @Override
            public void setOverlay(boolean on) {
                DevToolManager.this.setOverlay(tool, on);
            }
        };
    }

    private static String overlayKey(DevTool<?> tool) {
        return "overlay." + tool.getId();
    }

    private static String optionKey(DevTool<?> tool, ToolOption option) {
        return "option." + tool.getId() + "." + option.getKey();
    }
}
