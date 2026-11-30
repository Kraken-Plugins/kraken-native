package com.kraken.client.ui.overlay;

import com.kraken.api.Client;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.Anchor;
import com.kraken.api.draw.DrawFont;
import com.kraken.api.draw.DrawItem;
import com.kraken.api.highlight.HighlightCategory;
import com.kraken.api.highlight.HighlightConfig;
import com.kraken.api.internal.draw.DrawHook;
import com.kraken.api.internal.draw.WireDrawList;
import com.kraken.api.internal.draw.WireSprite;
import com.kraken.api.mapping.Mapping;
import com.kraken.api.memory.Memory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WorldLayer} and {@link TileHighlighter}: where a layer's tiles and items go, and how tile marks become the
 * game's tile highlight channels.
 */
class WorldLayerTest {

    private static final Color FILL = new Color(0, 0, 0, 50);
    private static final WorldPoint HERE = new WorldPoint(3200, 3200, 0);
    private static final DrawFont FONT = DrawFont.of(new Font(Font.DIALOG, Font.BOLD, 12), 1);

    private Client client;
    private boolean worldShown = true;
    private final List<WireDrawList> sent = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        client = new Client(new Zeros(), Objects.requireNonNull(Mapping.bundled("241.3"), "bundled 241.3 mapping"));
        client.getHighlights().setInvoker(batch -> {
        });
        client.getDrawList().setHook(new DrawHook() {
            @Override
            public void sprites(List<WireSprite> sprites) {
            }

            @Override
            public void list(WireDrawList list) {
                sent.add(list);
            }
        });
    }

    private WorldLayer layer() {
        return new WorldLayer(() -> worldShown, () -> FONT, client);
    }

    private static TileMark mark(int x, Color stroke) {
        return new TileMark(new WorldPoint(3200 + x, 3200, 0), stroke, FILL, 2);
    }

    private static DrawItem.Text label(String text) {
        return DrawItem.Text.label(Anchor.tile(HERE), text, FONT, Color.WHITE);
    }

    private int tileChannels() {
        return client.getHighlights().heldChannels().getOrDefault(HighlightCategory.TILE, Set.of()).size();
    }

    private WireDrawList lastSent() {
        client.getDrawList().flush();
        return sent.isEmpty() ? null : sent.get(sent.size() - 1);
    }

    @Test
    void tilesGoToTheGameAndItemsToTheDrawList() {
        WorldLayer layer = layer();
        layer.set(List.of(mark(0, Color.CYAN), mark(1, Color.CYAN), mark(2, Color.RED)), List.of(label("a")));

        assertEquals(2, tileChannels(), "one channel for each colour");
        assertEquals(1, lastSent().items().size(), "only the label is left for the draw list");
    }

    @Test
    void tilesThatFindNoChannelJoinTheDrawList() {
        int free = client.getHighlights().channelMax() + 1;
        List<TileMark> marks = new ArrayList<>();
        for (int i = 0; i < free + 1; i++) {
            marks.add(mark(i, new Color(i * 5, 0, 0)));
        }
        layer().set(marks, List.of(label("a")));

        assertEquals(free, tileChannels(), "every channel is taken");
        List<WireDrawList.Item> items = lastSent().items();
        assertEquals(2, items.size());
        assertEquals(WireDrawList.TILE_AREA, items.get(0).kind(), "the tile first, under the label");
        assertEquals(WireDrawList.ANCHOR_TILE, items.get(0).anchor().kind());
    }

    @Test
    void nothingIsDrawnWhileTheGameIsntLoggedIn() {
        WorldLayer layer = layer();
        layer.set(List.of(mark(0, Color.CYAN)), List.of(label("a")));
        assertEquals(1, tileChannels());
        assertEquals(1, lastSent().items().size());

        worldShown = false;
        layer.set(List.of(mark(0, Color.CYAN)), List.of(label("a")));
        assertEquals(0, tileChannels(), "the tiles are unlit, to be lit again once the scene is back");
        assertTrue(lastSent().items().isEmpty());
    }

    @Test
    void closingGivesEverythingBack() {
        WorldLayer layer = layer();
        layer.set(List.of(mark(0, Color.CYAN)), List.of(label("a")));
        assertEquals(1, tileChannels());
        assertEquals(1, lastSent().items().size());

        layer.close();
        assertEquals(0, tileChannels());
        assertTrue(lastSent().items().isEmpty());
        layer.set(List.of(mark(0, Color.CYAN)), List.of(label("a")));
        assertEquals(0, tileChannels(), "a closed layer draws nothing");
        assertTrue(lastSent().items().isEmpty());
    }

    @Test
    void aTilesStyleIsItsOutlineColourWithTheFillsOpacity() {
        HighlightConfig style = TileHighlighter.style(new TileMark(HERE, new Color(255, 0, 0, 200), FILL, 2.4f));
        assertEquals(new Color(255, 0, 0, 50), style.highlightColour(), "the fill takes the outline's colour");
        assertEquals(2, style.outlineWidth());
        assertTrue(style.enableTileOutline());
        assertTrue(style.enableTileFill());
        assertFalse(style.enableModelOutline());
        assertFalse(style.alwaysOnTop(), "inside the scene, as the game's own markers are");

        HighlightConfig outlineOnly = TileHighlighter.style(new TileMark(HERE, new Color(255, 0, 0, 90), null, 1));
        assertFalse(outlineOnly.enableTileFill());
        assertEquals(Color.RED, outlineOnly.highlightColour(), "an outline alone is opaque");
        HighlightConfig fillOnly = TileHighlighter.style(new TileMark(HERE, null, new Color(0, 0, 255, 80), 1));
        assertFalse(fillOnly.enableTileOutline());
        assertEquals(new Color(0, 0, 255, 80), fillOnly.highlightColour());
        assertNull(TileHighlighter.style(new TileMark(HERE, null, null, 1)), "nothing to draw");
        assertEquals(TileHighlighter.MAX_WIDTH, TileHighlighter.style(new TileMark(HERE, Color.RED, null, 99))
                .outlineWidth());
    }

    @Test
    void tilesThatFindNoChannelAreHandedBack() {
        TileHighlighter highlighter = new TileHighlighter(client.getHighlights());
        int free = client.getHighlights().channelMax() + 1;
        List<TileMark> marks = new ArrayList<>();
        for (int i = 0; i < free + 3; i++) {
            marks.add(mark(i, new Color(i * 5, 0, 0)));
        }
        List<TileMark> unlit = highlighter.set(marks);
        assertEquals(free, tileChannels(), "every channel is taken");
        assertEquals(marks.subList(free, free + 3), unlit, "the styles past the last channel");

        assertEquals(List.of(), highlighter.set(marks.subList(0, 2)));
        assertEquals(2, tileChannels(), "unused styles give their channels back");
        assertEquals(2, highlighter.styles().size());

        highlighter.release();
        assertEquals(0, tileChannels());
        assertEquals(marks.subList(0, 1), highlighter.set(marks.subList(0, 1)), "released: nothing is lit");
    }

    /**
     * A process image that reads zeros: a client with no game loaded.
     */
    private static final class Zeros implements Memory {
        @Override
        public byte[] read(long address, int length) {
            return new byte[length];
        }

        @Override
        public long moduleBase() {
            return 0;
        }

        @Override
        public long moduleSize() {
            return 0;
        }

        @Override
        public boolean isValid() {
            return true;
        }
    }
}
