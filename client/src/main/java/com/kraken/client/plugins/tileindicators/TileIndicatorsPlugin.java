package com.kraken.client.plugins.tileindicators;

import com.google.inject.Inject;
import com.google.inject.Provides;
import com.kraken.api.Client;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.LocalPoint;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.eventbus.Subscribe;
import com.kraken.api.events.ClientTick;
import com.kraken.api.gameval.VarbitID;
import com.kraken.api.scene.Tile;
import com.kraken.api.scene.WorldView;
import com.kraken.client.plugins.Plugin;
import com.kraken.client.plugins.PluginDescriptor;
import com.kraken.client.plugins.config.ConfigManager;
import com.kraken.client.ui.overlay.TileMark;
import com.kraken.client.ui.overlay.WorldLayer;
import com.kraken.client.ui.overlay.WorldOverlays;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

/**
 * Marks the tile the player is walking to, the tile under the mouse and the tile the server has the player on, each
 * as its settings ask. The destination is the tile the game flags after a click; the hovered tile is the one its Walk
 * here option would walk to. Nothing is marked during cutscenes.
 *
 * <p>The marks go to a {@link WorldLayer} every client tick, on the client thread: the game draws them as its own
 * tile highlights where it can, and they are drawn over the game's frames otherwise.
 */
@PluginDescriptor(
        name = "Tile Indicators",
        description = "Highlight the tile you are currently moving to",
        tags = {"highlight", "overlay"},
        enabledByDefault = false
)
public class TileIndicatorsPlugin extends Plugin {

    @Inject
    private Client client;

    @Inject
    private TileIndicatorsConfig config;

    @Inject
    private WorldOverlays worldOverlays;

    /**
     * The marks drawn on the scene, held from {@code startUp} to {@code shutDown}.
     */
    private volatile WorldLayer worldLayer;

    @Provides
    TileIndicatorsConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(TileIndicatorsConfig.class);
    }

    @Override
    protected void startUp() {
        worldLayer = worldOverlays.createLayer();
    }

    @Override
    protected void shutDown() {
        WorldLayer layer = worldLayer;
        worldLayer = null;
        if (layer != null) {
            layer.close();
        }
    }

    @Subscribe
    public void onClientTick(ClientTick event) {
        WorldLayer layer = worldLayer;
        if (layer == null) {
            return;
        }
        if (client.getVarbitValue(VarbitID.CUTSCENE_STATUS) == 1) {
            layer.clear();
            return;
        }
        layer.set(marks(), List.of());
    }

    /**
     * The tiles to mark now.
     *
     * @return the hovered, destination and current tiles the settings ask for, in that order
     */
    private List<TileMark> marks() {
        List<TileMark> marks = new ArrayList<>(3);
        WorldView view = client.getTopLevelWorldView();
        if (config.highlightHoveredTile() && view != null) {
            Tile tile = view.getSelectedSceneTile();
            add(marks, tile == null ? null : tile.getWorldLocation(), config.highlightHoveredColor(),
                    config.hoveredTileBorderWidth(), config.hoveredTileFillColor());
        }
        if (config.highlightDestinationTile()) {
            LocalPoint destination = client.getLocalDestinationLocation();
            add(marks, destination == null ? null : WorldPoint.fromLocal(client, destination),
                    config.highlightDestinationColor(), config.destinationTileBorderWidth(),
                    config.destinationTileFillColor());
        }
        if (config.highlightCurrentTile()) {
            Player player = client.getLocalPlayer();
            add(marks, player == null ? null : player.getWorldLocation(), config.highlightCurrentColor(),
                    config.currentTileBorderWidth(), config.currentTileFillColor());
        }
        return marks;
    }

    /**
     * Adds one tile's mark, if there is a tile.
     *
     * @param marks       the marks
     * @param tile        the tile, or null to add nothing
     * @param color       the outline colour
     * @param borderWidth the outline's width
     * @param fillColor   the fill colour
     */
    private static void add(List<TileMark> marks, WorldPoint tile, Color color, double borderWidth, Color fillColor) {
        if (tile != null) {
            marks.add(new TileMark(tile, color, fillColor, (float) borderWidth));
        }
    }
}
