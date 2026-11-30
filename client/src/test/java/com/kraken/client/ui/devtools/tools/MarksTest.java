package com.kraken.client.ui.devtools.tools;

import com.kraken.api.Client;
import com.kraken.api.GameFixture;
import com.kraken.api.actor.NPC;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.Anchor;
import com.kraken.api.draw.DrawItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Marks.Builder} over the {@link GameFixture}: the draw list items the dev tools' marks become, and the tiles
 * and actors they are tied to.
 */
class MarksTest {

    private static final Color COLOR = Color.ORANGE;
    private static final Color FILL = new Color(255, 200, 0, 30);

    private Client client;
    private Marks.Builder marks;

    @BeforeEach
    void setUp() throws IOException {
        GameFixture game = new GameFixture();
        client = new Client(game.memory, game.map);
        marks = Marks.Builder.of(client);
    }

    private List<DrawItem> items() {
        return marks.build().items();
    }

    @Test
    void aSceneTileIsItsWorldTile() {
        Anchor anchor = marks.tile(1, 2, 3);
        assertEquals(Anchor.tile(new WorldPoint(GameFixture.BASE_X + 2, GameFixture.BASE_Z + 3, 1)), anchor);

        marks.outline(0, 2, 3, COLOR, FILL);
        DrawItem.TileArea tile = assertInstanceOf(DrawItem.TileArea.class, items().get(0));
        assertEquals(1, tile.sizeX());
        assertEquals(COLOR, tile.stroke());
        assertEquals(FILL, tile.fill());
        assertEquals(Anchor.tile(new WorldPoint(GameFixture.BASE_X + 2, GameFixture.BASE_Z + 3, 0)), tile.anchor());
    }

    @Test
    void actorsAreFollowedByTheirOwnAnchors() {
        NPC goblin = client.npc(5);
        Player zezima = client.getLocalPlayer();
        assertEquals(Anchor.npc(goblin), marks.actor(goblin));
        assertEquals(Anchor.player(zezima), marks.actor(zezima));

        marks.footprint(goblin, 2, COLOR, FILL).line(marks.actor(goblin).lift(60), marks.actor(zezima), COLOR);
        DrawItem.TileArea footprint = assertInstanceOf(DrawItem.TileArea.class, items().get(0));
        assertEquals(2, footprint.sizeX());
        assertEquals(Anchor.npc(goblin), footprint.anchor());
        DrawItem.Line line = assertInstanceOf(DrawItem.Line.class, items().get(1));
        assertEquals(60, line.anchor().lift());
        assertEquals(Anchor.player(zezima), line.to());
    }

    @Test
    void anEdgeRunsBetweenTwoCornersOfItsTile() {
        marks.edge(0, 4, 4, 0, COLOR).edge(0, 4, 4, 3, COLOR);
        DrawItem.Path south = assertInstanceOf(DrawItem.Path.class, items().get(0));
        assertFalse(south.closed());
        assertEquals(List.of(new DrawItem.Path.Offset(-64, -64), new DrawItem.Path.Offset(64, -64)), south.points());
        DrawItem.Path west = (DrawItem.Path) items().get(1);
        assertEquals(List.of(new DrawItem.Path.Offset(-64, 64), new DrawItem.Path.Offset(-64, -64)), west.points());
    }

    @Test
    void aCornerIsItsTilesSouthWestCornerWhileTheTileIsOnTheScene() {
        int last = GameFixture.BASE_X + GameFixture.SCENE_SIZE - 1;
        assertEquals(Anchor.tile(new WorldPoint(GameFixture.BASE_X + 2, GameFixture.BASE_Z + 3, 0)).offset(-64, -64),
                marks.corner(0, GameFixture.BASE_X + 2, GameFixture.BASE_Z + 3));

        assertTrue(marks.hasCorner(GameFixture.BASE_X, GameFixture.BASE_Z));
        assertTrue(marks.hasCorner(last, GameFixture.BASE_Z + GameFixture.SCENE_SIZE - 1));
        assertFalse(marks.hasCorner(GameFixture.BASE_X - 1, GameFixture.BASE_Z));
        assertFalse(marks.hasCorner(last + 1, GameFixture.BASE_Z), "past the last tile");
    }

    @Test
    void aLabelIsCentredAndCanBeMovedUp() {
        Anchor at = marks.tile(0, 1, 1);
        marks.label("Goblin", at, COLOR).label("x2", at, COLOR, 14).label("", at, COLOR).label("none", null, COLOR);
        assertEquals(2, items().size(), "empty text and a missing anchor draw nothing");
        DrawItem.Text first = assertInstanceOf(DrawItem.Text.class, items().get(0));
        DrawItem.Text second = (DrawItem.Text) items().get(1);
        assertEquals(DrawItem.Text.Align.CENTER, first.align());
        assertEquals(DrawItem.Text.Effect.SHADOW, first.effect());
        assertEquals(first.offsetY() - 14, second.offsetY(), "the second line sits 14 pixels higher");
        assertSame(first.font(), second.font());
    }

    @Test
    void aPointInTheAirIsLiftedFromTheGroundUnderIt() {
        int x = 2 * 128 + 10;
        int y = 3 * 128 + 20;
        int ground = client.getTopLevelWorldView().getTileHeight(x, y, client.getTopLevelWorldView().getPlane());
        Anchor air = marks.air(x, y, ground - 300);
        assertEquals(300, air.lift(), "300 units above the ground under it");
        assertEquals(Anchor.ANY_PLANE, air.plane());
        assertEquals(GameFixture.BASE_X + 2, air.id());
        assertEquals(10 - 64, air.dx());
        assertEquals(20 - 64, air.dy());
    }

    @Test
    void aMarkerIsOneImageForItsColours() {
        Anchor at = marks.tile(0, 1, 1);
        marks.marker(at, COLOR, FILL).marker(marks.tile(0, 2, 2), COLOR, FILL).marker(null, COLOR, FILL);
        assertEquals(2, items().size());
        DrawItem.Sprite first = assertInstanceOf(DrawItem.Sprite.class, items().get(0));
        DrawItem.Sprite second = (DrawItem.Sprite) items().get(1);
        assertSame(first.image(), second.image(), "the draw list sends an image once");
        assertEquals(-first.image().getWidth() / 2, first.offsetX(), "centred on its anchor");
    }

    @Test
    void aPathNeedsAnOriginAndTwoPoints() {
        marks.path(null, List.of(new DrawItem.Path.Offset(0, 0), new DrawItem.Path.Offset(0, 128)), COLOR)
                .path(marks.tile(0, 1, 1), List.of(new DrawItem.Path.Offset(0, 0)), COLOR)
                .line(null, marks.tile(0, 1, 1), COLOR);
        assertTrue(items().isEmpty());
        assertNull(marks.actor(null));
    }
}
