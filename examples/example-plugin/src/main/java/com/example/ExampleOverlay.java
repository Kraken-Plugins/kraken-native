package com.example;

import com.google.inject.Inject;
import com.kraken.api.Client;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.WorldPoint;
import com.kraken.client.ui.overlay.OverlayPanel;
import com.kraken.client.ui.overlay.OverlayPosition;
import com.kraken.client.ui.overlay.components.LineComponent;
import com.kraken.client.ui.overlay.components.TitleComponent;

import java.awt.Dimension;
import java.awt.Graphics2D;

/**
 * The Example plugin's panel: the ticks it counted and the player's world tile. Alt + drag moves and resizes it.
 */
public final class ExampleOverlay extends OverlayPanel {

    private final ExamplePlugin plugin;
    private final Client client;

    /**
     * Creates the panel at the top left.
     *
     * @param plugin the plugin whose count it shows
     * @param client the client, for the player's tile
     */
    @Inject
    ExampleOverlay(ExamplePlugin plugin, Client client) {
        super(plugin);
        this.plugin = plugin;
        this.client = client;
        setPosition(OverlayPosition.TOP_LEFT);
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        Player me = client.getLocalPlayer();
        if (!client.isLoggedIn() || me == null) {
            return null;
        }
        panelComponent.getChildren().add(TitleComponent.builder().text("Example").build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Ticks").right(String.valueOf(plugin.getTicks())).build());
        WorldPoint tile = me.getWorldLocation();
        if (tile != null) {
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("Tile").right(tile.getX() + ", " + tile.getY() + ", " + tile.getPlane()).build());
        }
        return super.render(graphics);
    }
}
