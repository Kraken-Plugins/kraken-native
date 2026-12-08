package com.example;

import com.kraken.client.plugins.config.Alpha;
import com.kraken.client.plugins.config.Config;
import com.kraken.client.plugins.config.ConfigGroup;
import com.kraken.client.plugins.config.ConfigItem;
import com.kraken.client.plugins.config.ShowIf;

import java.awt.Color;

/**
 * The Example plugin's settings page. The values are kept in the settings file as {@code example.<key>}.
 */
@ConfigGroup(ExampleConfig.GROUP)
public interface ExampleConfig extends Config {

    /**
     * The settings group.
     */
    String GROUP = "example";

    /**
     * Whether to mark the tile the player stands on.
     *
     * @return true to mark it
     */
    @ConfigItem(keyName = "markTile", name = "Mark my tile", description = "Marks the tile you're standing on.",
            position = 0)
    default boolean markTile() {
        return true;
    }

    /**
     * The mark's outline colour. Its fill is the same colour, mostly see-through.
     *
     * @return the colour
     */
    @Alpha
    @ShowIf(key = "markTile", values = {"true"})
    @ConfigItem(keyName = "tileColor", name = "Tile colour", description = "The colour of the mark on your tile.",
            position = 1)
    default Color tileColor() {
        return Color.CYAN;
    }
}
