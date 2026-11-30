package com.kraken.client.ui.overlay;

import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.Anchor;
import com.kraken.api.draw.DrawItem;

import java.awt.Color;
import java.util.Objects;

/**
 * One marked world tile of a {@link WorldLayer}: an outline and a fill. The game draws it as one of its own tile
 * highlights where it can, and the draw list draws it otherwise.
 *
 * @param tile        the tile
 * @param stroke      the outline's colour, or null for no outline
 * @param fill        the fill's colour, or null for no fill
 * @param strokeWidth the outline's width in the client's pixels
 */
public record TileMark(WorldPoint tile, Color stroke, Color fill, float strokeWidth) {

    /**
     * Checks the tile.
     *
     * @param tile        the tile
     * @param stroke      the outline's colour, or null for no outline
     * @param fill        the fill's colour, or null for no fill
     * @param strokeWidth the outline's width in the client's pixels
     */
    public TileMark {
        Objects.requireNonNull(tile, "tile");
    }

    /**
     * The mark as the draw list draws it.
     *
     * @return a one-tile area on the tile
     */
    public DrawItem.TileArea toItem() {
        return DrawItem.TileArea.tile(Anchor.tile(tile), stroke, fill, strokeWidth);
    }
}
