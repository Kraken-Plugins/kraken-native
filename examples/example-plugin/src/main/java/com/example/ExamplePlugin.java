package com.example;

import com.google.inject.Inject;
import com.google.inject.Provides;
import com.kraken.api.Client;
import com.kraken.api.GameState;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.eventbus.Subscribe;
import com.kraken.api.events.ClientTick;
import com.kraken.api.events.GameStateChanged;
import com.kraken.api.events.GameTick;
import com.kraken.client.callback.ClientThread;
import com.kraken.client.plugins.Plugin;
import com.kraken.client.plugins.PluginDescriptor;
import com.kraken.client.plugins.config.ConfigManager;
import com.kraken.client.ui.overlay.OverlayManager;
import com.kraken.client.ui.overlay.TileMark;
import com.kraken.client.ui.overlay.WorldLayer;
import com.kraken.client.ui.overlay.WorldOverlays;
import lombok.Getter;
import lombok.extern.java.Log;

import java.awt.Color;
import java.util.List;

/**
 * Counts the game ticks since it started, shows the count and the player's tile in a panel, and marks the player's
 * tile on the scene.
 *
 * <p>The count is only touched on the client thread: in the event handlers, in the {@code clientThread} task and in
 * the panel's {@code render}. It needs no locking.
 */
@Log(topic = "kraken")
@PluginDescriptor(
        name = "Example",
        description = "Counts game ticks and marks the tile you're standing on",
        tags = {"example", "tick", "tile"}
)
public class ExamplePlugin extends Plugin {

    private static final int FILL_ALPHA = 40;

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private ExampleConfig config;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private ExampleOverlay overlay;

    @Inject
    private WorldOverlays worldOverlays;

    /**
     * Game ticks since the plugin started or the player last logged in.
     */
    @Getter
    private int ticks;

    /**
     * The mark on the scene, held from {@code startUp} to {@code shutDown}.
     */
    private volatile WorldLayer layer;

    /**
     * Lets the plugin and its panel inject their settings.
     *
     * @param configManager the settings store
     * @return the settings
     */
    @Provides
    ExampleConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(ExampleConfig.class);
    }

    @Override
    protected void startUp() {
        clientThread.invoke(() -> ticks = 0);
        layer = worldOverlays.createLayer();
        overlayManager.add(overlay);
        log.info("Example plugin started");
    }

    @Override
    protected void shutDown() {
        overlayManager.remove(overlay);
        WorldLayer layer = this.layer;
        this.layer = null;
        if (layer != null) {
            layer.close();
        }
    }

    /**
     * Starts the count again at the login screen and on a world hop.
     *
     * @param event the new game state
     */
    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        if (event.getGameState() == GameState.LOGIN_SCREEN || event.getGameState() == GameState.HOPPING) {
            ticks = 0;
        }
    }

    /**
     * Counts a game tick.
     *
     * @param event the tick
     */
    @Subscribe
    public void onGameTick(GameTick event) {
        ticks++;
    }

    /**
     * Hands the mark on the player's tile to the scene, or clears it. The layer keeps what it was given, and setting
     * the same mark again costs nothing, so doing it every client tick is all the plugin has to do.
     *
     * @param event the client tick
     */
    @Subscribe
    public void onClientTick(ClientTick event) {
        WorldLayer layer = this.layer;
        if (layer == null) {
            return;
        }
        Player me = client.getLocalPlayer();
        WorldPoint tile = me == null ? null : me.getWorldLocation();
        if (!config.markTile() || tile == null) {
            layer.clear();
            return;
        }
        Color color = config.tileColor();
        Color fill = new Color(color.getRed(), color.getGreen(), color.getBlue(), FILL_ALPHA);
        layer.set(List.of(new TileMark(tile, color, fill, 2)), List.of());
    }
}
