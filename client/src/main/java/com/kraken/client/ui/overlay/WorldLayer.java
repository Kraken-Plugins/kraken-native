package com.kraken.client.ui.overlay;

import com.kraken.api.Client;
import com.kraken.api.draw.DrawFont;
import com.kraken.api.draw.DrawItem;
import com.kraken.api.draw.DrawLayer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * One plugin's drawing on the scene ({@link WorldOverlays}). Hand it everything to draw with {@link #set}, as often
 * as it changes; what was handed over stays drawn, following its tiles and actors every frame, until the next
 * {@link #set}, {@link #clear} or {@link #close}.
 *
 * <p>Thread-safe; {@link #set} reads the game's state, so call it on the client thread.
 */
public final class WorldLayer implements AutoCloseable {

    private final BooleanSupplier worldShown;
    private final Supplier<DrawFont> font;
    private final DrawLayer drawLayer;
    private final TileHighlighter tiles;
    private boolean closed;

    /**
     * A layer. Made by {@link WorldOverlays#createLayer}.
     *
     * @param worldShown whether there is a world to draw on, asked at every {@link #set}
     * @param font       the font labels are drawn in
     * @param client     the client, whose draw list and highlights the layer draws through
     */
    WorldLayer(BooleanSupplier worldShown, Supplier<DrawFont> font, Client client) {
        this.worldShown = worldShown;
        this.font = font;
        this.drawLayer = client.getDrawList().createLayer();
        this.tiles = new TileHighlighter(client.getHighlights());
    }

    /**
     * Replaces what the layer draws. Marked tiles become the game's tile highlights; the items, and the tiles that
     * found no highlight channel, go to the draw list. Setting the same things again changes nothing, and nothing is
     * drawn while there is no world to draw on.
     *
     * @param marks the tiles to mark, drawn under the items
     * @param items the shapes, sprites and texts to draw, in this order
     */
    public synchronized void set(Collection<TileMark> marks, List<? extends DrawItem> items) {
        if (closed) {
            return;
        }
        if (!worldShown.getAsBoolean()) {
            tiles.clear();
            drawLayer.clear();
            return;
        }
        List<TileMark> unlit = tiles.set(marks);
        List<DrawItem> all = new ArrayList<>(unlit.size() + items.size());
        for (TileMark mark : unlit) {
            all.add(mark.toItem());
        }
        all.addAll(items);
        drawLayer.set(all);
    }

    /**
     * Replaces what the layer draws with items alone.
     *
     * @param items the shapes, sprites and texts to draw, in this order
     */
    public void set(List<? extends DrawItem> items) {
        set(List.of(), items);
    }

    /**
     * Stops drawing everything.
     */
    public void clear() {
        set(List.of(), List.of());
    }

    /**
     * The font labels on the scene are drawn in ({@link WorldOverlays#font()}).
     *
     * @return the font
     */
    public DrawFont font() {
        return font.get();
    }

    /**
     * Stops drawing everything and gives back what the layer holds: its draw list layer and its tile highlight
     * channels. Using it afterwards does nothing.
     */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        tiles.release();
        drawLayer.close();
    }
}
