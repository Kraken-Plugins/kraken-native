package com.kraken.client.plugins.groundmarkers;

import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.Anchor;
import com.kraken.api.draw.DrawFont;
import com.kraken.api.draw.DrawItem;
import com.kraken.client.ui.overlay.TileMark;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How {@link GroundMarkerPlugin} reads and writes marked tiles: the export JSON, marking and unmarking, merging an
 * import, and the regions a loaded area covers.
 */
class GroundMarkerPluginTest {

    private static final int LUMBRIDGE = 12850;

    @Test
    void marksAreDrawnOnThePlayersPlaneNearThePlayer() {
        WorldPoint player = new WorldPoint(3200, 3200, 0);
        ColorTileMarker near = new ColorTileMarker(new WorldPoint(3210, 3200, 0), Color.RED, "a");
        ColorTileMarker far = new ColorTileMarker(
                new WorldPoint(3200 + GroundMarkerPlugin.MAX_DRAW_DISTANCE, 3200, 0), null, null);
        ColorTileMarker upstairs = new ColorTileMarker(new WorldPoint(3201, 3200, 1), null, null);
        List<ColorTileMarker> marks = List.of(near, far, upstairs);
        assertEquals(List.of(near), GroundMarkerPlugin.shown(marks, 0, player));
        assertEquals(List.of(upstairs), GroundMarkerPlugin.shown(marks, 1, new WorldPoint(3200, 3200, 1)));
        assertEquals(List.of(near, far), GroundMarkerPlugin.shown(marks, 0, null), "the player's tile is unknown");
    }

    @Test
    void aMarkIsATileInItsColourAndALabelIfItHasOne() {
        WorldPoint tile = new WorldPoint(3210, 3200, 0);
        List<ColorTileMarker> marks = List.of(new ColorTileMarker(tile, new Color(255, 0, 0, 128), "Here"),
                new ColorTileMarker(tile.dx(1), null, ""));
        assertEquals(List.of(new TileMark(tile, new Color(255, 0, 0, 128), new Color(0, 0, 0, 50), 2f),
                        new TileMark(tile.dx(1), Color.YELLOW, new Color(0, 0, 0, 50), 2f)),
                GroundMarkerPlugin.tileMarks(marks, Color.YELLOW, 2, 50));
        assertEquals(new Color(0, 0, 0, 255), GroundMarkerPlugin.tileMarks(marks, Color.YELLOW, 2, 999).get(0).fill(),
                "the opacity is kept in range");

        DrawFont font = DrawFont.of(new Font(Font.DIALOG, Font.BOLD, 12), 1);
        assertEquals(List.of(DrawItem.Text.label(Anchor.tile(tile), "Here", font, Color.RED)),
                GroundMarkerPlugin.labels(marks, Color.YELLOW, font), "labels are drawn opaque");
    }

    @Test
    void readsExportsWithEachColourForm() {
        List<GroundMarkerPoint> points = GroundMarkerPlugin.parse("[{\"regionId\":12850,\"regionX\":20,"
                + "\"regionY\":30,\"z\":0,\"color\":\"#FFFF0000\",\"label\":\"Here\"},"
                + "{\"regionId\":12850,\"regionX\":21,\"regionY\":30,\"z\":0,\"color\":\"#00FF00\"},"
                + "{\"regionId\":12850,\"regionX\":22,\"regionY\":30,\"z\":1,"
                + "\"color\":{\"value\":-16776961,\"falpha\":0.0}},"
                + "{\"regionId\":12850,\"regionX\":23,\"regionY\":30,\"z\":0}]");
        assertEquals(4, points.size());
        assertEquals(Color.RED, points.get(0).getColor());
        assertEquals("Here", points.get(0).getLabel());
        assertEquals(new Color(0, 255, 0), points.get(1).getColor(), "#RRGGBB is opaque");
        assertEquals(Color.BLUE, points.get(2).getColor(), "the older object form");
        assertNull(points.get(3).getColor(), "no colour uses the tile colour");
        assertNull(points.get(3).getLabel());
    }

    @Test
    void writesColoursAsAlphaRedGreenBlue() {
        String json = GroundMarkerPlugin.GSON.toJson(List.of(
                new GroundMarkerPoint(LUMBRIDGE, 1, 2, 0, new Color(255, 255, 0, 128), null)));
        assertTrue(json.contains("\"color\":\"#80FFFF00\""), json);
        assertEquals(List.of(new GroundMarkerPoint(LUMBRIDGE, 1, 2, 0, null, null)), GroundMarkerPlugin.parse(json));
    }

    @Test
    void anythingButAListOfMarksReadsAsNone() {
        assertEquals(List.of(), GroundMarkerPlugin.parse(""));
        assertEquals(List.of(), GroundMarkerPlugin.parse("not json"));
        assertEquals(List.of(), GroundMarkerPlugin.parse("{\"regionId\":1}"));
    }

    @Test
    void markingAMarkedTileUnmarksIt() {
        GroundMarkerPoint red = new GroundMarkerPoint(LUMBRIDGE, 5, 6, 0, Color.RED, "a");
        GroundMarkerPoint other = new GroundMarkerPoint(LUMBRIDGE, 7, 8, 0, Color.RED, null);
        List<GroundMarkerPoint> marked = GroundMarkerPlugin.toggle(List.of(other), red);
        assertEquals(List.of(other, red), marked);
        GroundMarkerPoint sameTileOtherColour = new GroundMarkerPoint(LUMBRIDGE, 5, 6, 0, Color.BLUE, null);
        assertEquals(List.of(other), GroundMarkerPlugin.toggle(marked, sameTileOtherColour),
                "the colour and label don't make it another tile");
    }

    @Test
    void anImportAddsOnlyTilesNotMarkedYet() {
        GroundMarkerPoint mine = new GroundMarkerPoint(LUMBRIDGE, 5, 6, 0, Color.RED, null);
        GroundMarkerPoint theirs = new GroundMarkerPoint(LUMBRIDGE, 5, 6, 0, Color.BLUE, "theirs");
        GroundMarkerPoint fresh = new GroundMarkerPoint(LUMBRIDGE, 9, 9, 2, Color.BLUE, null);
        List<GroundMarkerPoint> merged = GroundMarkerPlugin.merge(List.of(mine), List.of(theirs, fresh));
        assertEquals(List.of(mine, fresh), merged);
        assertEquals(Color.RED, merged.get(0).getColor(), "the existing mark is kept as it was");
    }

    @Test
    void aLoadedAreaCoversTheRegionsItOverlaps() {
        // A 104-tile scene starting 8 tiles into a region spans two regions each way
        int baseX = 49 * 64 + 8;
        int baseY = 49 * 64 + 8;
        int west = baseX >> 6;
        int south = baseY >> 6;
        assertArrayEquals(new int[]{west << 8 | south, west << 8 | south + 1, (west + 1) << 8 | south,
                (west + 1) << 8 | south + 1}, GroundMarkerPlugin.regions(baseX, baseY, 104, 104));
        assertEquals(new WorldPoint(3200, 3200, 0).getRegionID(), (west + 1) << 8 | south + 1);
        assertArrayEquals(new int[0], GroundMarkerPlugin.regions(-1, -1, 104, 104), "an unread scene");
    }

    @Test
    void aTileIsFoundWhateverTheColourAndLabel() {
        GroundMarkerPoint mark = new GroundMarkerPoint(LUMBRIDGE, 5, 6, 0, Color.RED, "a");
        GroundMarkerPoint tile = new GroundMarkerPoint(LUMBRIDGE, 5, 6, 0, null, null);
        assertSame(mark, GroundMarkerPlugin.find(List.of(mark), tile));
        assertNull(GroundMarkerPlugin.find(List.of(mark), new GroundMarkerPoint(LUMBRIDGE, 5, 6, 1, null, null)),
                "another plane");
    }

    @Test
    void replacingAMarkKeepsItsPlace() {
        GroundMarkerPoint first = new GroundMarkerPoint(LUMBRIDGE, 1, 1, 0, Color.RED, null);
        GroundMarkerPoint second = new GroundMarkerPoint(LUMBRIDGE, 2, 2, 0, Color.RED, null);
        GroundMarkerPoint relabelled = new GroundMarkerPoint(LUMBRIDGE, 1, 1, 0, Color.BLUE, "here");
        List<GroundMarkerPoint> replaced = GroundMarkerPlugin.replace(List.of(first, second), relabelled);
        assertEquals(List.of(first, second), replaced);
        assertEquals("here", replaced.get(0).getLabel());
        assertEquals(Color.BLUE, replaced.get(0).getColor());
        GroundMarkerPoint elsewhere = new GroundMarkerPoint(LUMBRIDGE, 9, 9, 0, Color.BLUE, null);
        assertEquals(List.of(first, second), GroundMarkerPlugin.replace(List.of(first, second), elsewhere),
                "an unmarked tile isn't marked by a replace");
    }

    @Test
    void recolouringARegionKeepsItsLabels() {
        GroundMarkerPoint labelled = new GroundMarkerPoint(LUMBRIDGE, 1, 1, 0, Color.RED, "a");
        GroundMarkerPoint plain = new GroundMarkerPoint(LUMBRIDGE, 2, 2, 0, null, null);
        List<GroundMarkerPoint> recoloured = GroundMarkerPlugin.recolorAll(List.of(labelled, plain), Color.YELLOW);
        assertEquals(Color.YELLOW, recoloured.get(0).getColor());
        assertEquals("a", recoloured.get(0).getLabel());
        assertEquals(Color.YELLOW, recoloured.get(1).getColor());
        assertNull(recoloured.get(1).getLabel());
    }
}
