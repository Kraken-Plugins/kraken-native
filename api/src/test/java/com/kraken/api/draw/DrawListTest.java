package com.kraken.api.draw;

import com.kraken.api.Client;
import com.kraken.api.GameFixture;
import com.kraken.api.actor.NPC;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.LocalPoint;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.internal.draw.DrawHook;
import com.kraken.api.internal.draw.WireDrawList;
import com.kraken.api.internal.draw.WireSprite;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DrawList}, {@link DrawLayer}, {@link Anchor} and {@link DrawFont} over the {@link GameFixture}: how layers
 * combine into what the hook is sent, when it is sent, how each kind of item and anchor goes out, and how sprites and
 * a text's characters are placed in the atlas and sent before the items that use them.
 */
class DrawListTest {

    private Client client;
    private DrawList drawList;
    private NPC goblin;
    private final Hook hook = new Hook();

    /**
     * A hook that keeps what it is sent, in order, and can be made to fail.
     */
    private static final class Hook implements DrawHook {
        final List<Object> sent = new ArrayList<>();
        int failures;

        @Override
        public void sprites(List<WireSprite> sprites) {
            fail();
            sent.add(List.copyOf(sprites));
        }

        @Override
        public void list(WireDrawList list) {
            fail();
            sent.add(list);
        }

        private void fail() {
            if (failures > 0) {
                failures--;
                throw new UncheckedIOException(new IOException("closed"));
            }
        }

        WireDrawList lastList() {
            for (int i = sent.size() - 1; i >= 0; i--) {
                if (sent.get(i) instanceof WireDrawList list) {
                    return list;
                }
            }
            return null;
        }

        long lists() {
            return sent.stream().filter(WireDrawList.class::isInstance).count();
        }
    }

    /**
     * Lays out the fixture and a client over it.
     *
     * @throws IOException if the bundled mapping can't be read
     */
    @BeforeEach
    void setUp() throws IOException {
        GameFixture game = new GameFixture();
        client = new Client(game.memory, game.map);
        drawList = client.getDrawList();
        goblin = client.npc(5);
    }

    private DrawItem.TileArea tile(Color stroke) {
        return new DrawItem.TileArea(Anchor.npc(goblin), 1, 1, stroke, null, 2);
    }

    private static BufferedImage image(int width, int height, int argb) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, argb);
            }
        }
        return image;
    }

    private static final Font FONT = new Font(Font.DIALOG, Font.BOLD, 12);

    @SuppressWarnings("unchecked")
    private List<WireSprite> spritesSent(int at) {
        return (List<WireSprite>) hook.sent.get(at);
    }

    private <T extends WireDrawList.Item> T only(Class<T> type) {
        List<WireDrawList.Item> items = hook.lastList().items();
        assertEquals(1, items.size());
        return assertInstanceOf(type, items.get(0));
    }

    @Test
    void anAnchorNamesTheNpcByIndexAndCreationCycle() {
        Anchor anchor = Anchor.npc(goblin).offset(-64, 32).lift(240).offset(1, 1).lift(10);
        assertEquals(Anchor.Kind.NPC, anchor.kind());
        assertEquals(5, anchor.id());
        assertEquals(1000, anchor.check());
        assertEquals(Anchor.ANY_PLANE, anchor.plane());
        assertEquals(-63, anchor.dx());
        assertEquals(33, anchor.dy());
        assertEquals(250, anchor.lift());
        assertEquals(Anchor.Kind.NPC_TILE, Anchor.npcTile(goblin).kind());
    }

    @Test
    void anAnchorNamesAPlayerByIndexAndAddress() {
        Player zezima = client.getLocalPlayer();
        Anchor drawn = Anchor.player(zezima);
        assertEquals(Anchor.Kind.PLAYER, drawn.kind());
        assertEquals(7, drawn.id());
        assertEquals((int) zezima.getAddress(), drawn.check());
        assertEquals(Anchor.ANY_PLANE, drawn.plane());
        assertEquals(Anchor.Kind.PLAYER_TILE, Anchor.playerTile(zezima).kind());
    }

    @Test
    void aTileAnchorKeepsItsWorldTileAndPlane() {
        Anchor anchor = Anchor.tile(new WorldPoint(3205, 3210, 1));
        assertEquals(Anchor.Kind.TILE, anchor.kind());
        assertEquals(3205, anchor.id());
        assertEquals(3210, anchor.check());
        assertEquals(1, anchor.plane());
        assertEquals(Anchor.ANY_PLANE, anchor.onAnyPlane().plane());
    }

    @Test
    void aLocalPointBecomesItsWorldTileAndItsPlaceInTheTile() {
        Anchor anchor = Anchor.local(client, new LocalPoint(2 * 128 + 10, 3 * 128 + 127, 0), 0);
        assertEquals(Anchor.Kind.TILE, anchor.kind());
        assertEquals(GameFixture.BASE_X + 2, anchor.id());
        assertEquals(GameFixture.BASE_Z + 3, anchor.check());
        assertEquals(10 - 64, anchor.dx(), "measured from the tile's centre");
        assertEquals(127 - 64, anchor.dy());
        assertEquals(0, anchor.plane());
    }

    @Test
    void itemsGoOutOnceAHookConnectsAndAgainOnReconnect() {
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(tile(Color.CYAN)));
        drawList.flush();
        assertEquals(0, hook.lists(), "nothing goes out before a hook connects");

        drawList.setHook(hook);
        assertEquals(1, hook.lists());
        WireDrawList.TileArea item = only(WireDrawList.TileArea.class);
        assertEquals(WireDrawList.TILE_AREA, item.kind());
        assertEquals(new WireDrawList.Anchor(WireDrawList.ANCHOR_NPC, WireDrawList.ANY_PLANE, 5, 1000, 0, 0, 0),
                item.anchor());
        assertEquals(Color.CYAN.getRGB(), item.stroke());
        assertEquals(0, item.fill(), "no fill");
        assertEquals(32, item.strokeWidth(), "2 pixels in sixteenths");

        drawList.setHook(null);
        drawList.setHook(hook);
        assertEquals(2, hook.lists(), "a reconnect is sent everything again");
    }

    @Test
    void unchangedItemsArentSentAgain() {
        drawList.setHook(hook);
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(tile(Color.CYAN)));
        drawList.flush();
        layer.set(List.of(tile(Color.CYAN)));
        drawList.flush();
        assertEquals(1, hook.lists());

        layer.set(List.of(tile(Color.RED)));
        drawList.flush();
        assertEquals(2, hook.lists());
    }

    @Test
    void layersDrawInTheOrderTheyWereTakenAndClosingOneRemovesItsItems() {
        drawList.setHook(hook);
        DrawLayer first = drawList.createLayer();
        DrawLayer second = drawList.createLayer();
        second.set(List.of(tile(Color.RED)));
        first.set(List.of(tile(Color.CYAN)));
        drawList.flush();
        List<WireDrawList.Item> items = hook.lastList().items();
        assertEquals(Color.CYAN.getRGB(), ((WireDrawList.TileArea) items.get(0)).stroke());
        assertEquals(Color.RED.getRGB(), ((WireDrawList.TileArea) items.get(1)).stroke());

        first.close();
        drawList.flush();
        assertEquals(1, hook.lastList().items().size());
        assertThrows(IllegalStateException.class, () -> first.set(List.of()));

        second.clear();
        drawList.flush();
        assertTrue(hook.lastList().items().isEmpty(), "an empty list tells the hook to draw nothing");
    }

    @Test
    void anImageGoesIntoTheAtlasOncePremultipliedAndBeforeTheListUsingIt() {
        drawList.setHook(hook);
        BufferedImage label = image(3, 2, 0x80ff0000);
        Anchor anchor = Anchor.npc(goblin).lift(240);
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(new DrawItem.Sprite(anchor, label, -1, -2), new DrawItem.Sprite(anchor, label, 4, 5)));
        drawList.flush();

        assertEquals(2, hook.sent.size());
        List<WireSprite> sprites = spritesSent(0);
        assertEquals(1, sprites.size(), "the same image is placed once");
        WireSprite sprite = sprites.get(0);
        assertEquals(3, sprite.width());
        assertEquals(2, sprite.height());
        assertTrue(sprite.y() > WireDrawList.ATLAS_WHITE, "below the white corner");
        int half = 0x80 << 24 | ((0xff * 0x80 + 127) / 255) << 16;
        assertArrayEquals(new int[]{half, half, half, half, half, half}, sprite.pixels());

        List<WireDrawList.Item> items = ((WireDrawList) hook.sent.get(1)).items();
        WireDrawList.Sprite first = assertInstanceOf(WireDrawList.Sprite.class, items.get(0));
        assertEquals(WireDrawList.SPRITE, first.kind());
        assertEquals(sprite.x(), first.atlasX());
        assertEquals(sprite.y(), first.atlasY());
        assertEquals(-1, first.offsetX());
        assertEquals(-2, first.offsetY());
        assertEquals(240, first.anchor().lift());
        assertEquals(4, ((WireDrawList.Sprite) items.get(1)).offsetX());

        layer.set(List.of(new DrawItem.Sprite(anchor, label, 0, 0)));
        drawList.flush();
        assertEquals(3, hook.sent.size(), "a placed image isn't sent again");
    }

    @Test
    void aFailedSendSendsEverythingAgainNextPass() {
        drawList.setHook(hook);
        DrawLayer layer = drawList.createLayer();
        BufferedImage label = image(2, 2, 0xffffffff);
        hook.failures = 1;
        layer.set(List.of(new DrawItem.Sprite(Anchor.npc(goblin), label, 0, 0)));
        drawList.flush();
        assertTrue(hook.sent.isEmpty());

        drawList.flush();
        assertEquals(2, hook.sent.size(), "the sprite again, then the list");
    }

    @Test
    void spritesThatDontFitTheAtlasAreLeftOut() {
        drawList.setHook(hook);
        DrawLayer layer = drawList.createLayer();
        BufferedImage huge = image(WireDrawList.ATLAS_SIZE, WireDrawList.ATLAS_SIZE, 0xffffffff);
        layer.set(List.of(new DrawItem.Sprite(Anchor.npc(goblin), huge, 0, 0), tile(Color.CYAN)));
        drawList.flush();
        assertEquals(1, hook.sent.size(), "no sprites to send");
        assertEquals(1, hook.lastList().items().size(), "the tile still goes");
    }

    @Test
    void itemsPastTheCapAreLeftOut() {
        drawList.setHook(hook);
        List<DrawItem> items = new ArrayList<>();
        for (int i = 0; i < WireDrawList.MAX_ITEMS + 5; i++) {
            items.add(new DrawItem.TileArea(Anchor.npc(goblin).offset(i, 0), 1, 1, Color.CYAN, null, 1));
        }
        drawList.createLayer().set(items);
        drawList.flush();
        assertEquals(WireDrawList.MAX_ITEMS, hook.lastList().items().size());
    }

    @Test
    void aTileAnchorGoesOutWithItsPlaneAndAPlayerWithItsAddress() {
        drawList.setHook(hook);
        Player zezima = client.getLocalPlayer();
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(DrawItem.TileArea.tile(Anchor.tile(new WorldPoint(3201, 3202, 2)).offset(3, 4), Color.CYAN,
                null, 1)));
        drawList.flush();
        assertEquals(new WireDrawList.Anchor(WireDrawList.ANCHOR_TILE, 2, 3201, 3202, 3, 4, 0),
                only(WireDrawList.TileArea.class).anchor());

        layer.set(List.of(DrawItem.TileArea.tile(Anchor.tile(new WorldPoint(3201, 3202, 2)).onAnyPlane(), Color.CYAN,
                null, 1)));
        drawList.flush();
        assertEquals(WireDrawList.ANY_PLANE, only(WireDrawList.TileArea.class).anchor().plane());

        layer.set(List.of(DrawItem.TileArea.tile(Anchor.playerTile(zezima), Color.CYAN, null, 1)));
        drawList.flush();
        assertEquals(new WireDrawList.Anchor(WireDrawList.ANCHOR_PLAYER_TILE, WireDrawList.ANY_PLANE, 7,
                (int) zezima.getAddress(), 0, 0, 0), only(WireDrawList.TileArea.class).anchor());
    }

    @Test
    void aPathGoesOutWithItsPointsAndOnlyAClosedOneIsFilled() {
        drawList.setHook(hook);
        Anchor anchor = Anchor.tile(new WorldPoint(3201, 3202, 0));
        List<DrawItem.Path.Offset> corners = List.of(new DrawItem.Path.Offset(-64, -64),
                new DrawItem.Path.Offset(64, -64), new DrawItem.Path.Offset(64, 64));
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(new DrawItem.Path(anchor, corners, true, Color.RED, Color.BLUE, 1.5f)));
        drawList.flush();
        WireDrawList.Path closed = only(WireDrawList.Path.class);
        assertTrue(closed.closed());
        assertEquals(Color.RED.getRGB(), closed.stroke());
        assertEquals(Color.BLUE.getRGB(), closed.fill());
        assertEquals(24, closed.strokeWidth(), "1.5 pixels in sixteenths");
        assertEquals(List.of(new WireDrawList.Offset(-64, -64), new WireDrawList.Offset(64, -64),
                new WireDrawList.Offset(64, 64)), closed.offsets());
        assertEquals(3, hook.lastList().points());

        layer.set(List.of(new DrawItem.Path(anchor, corners, false, Color.RED, Color.BLUE, 1)));
        drawList.flush();
        assertEquals(0, only(WireDrawList.Path.class).fill(), "an open path has nothing to fill");

        assertThrows(IllegalArgumentException.class,
                () -> new DrawItem.Path(anchor, corners.subList(0, 1), false, Color.RED, null, 1));
    }

    @Test
    void aLineGoesOutWithBothItsEnds() {
        drawList.setHook(hook);
        Anchor from = Anchor.npc(goblin).lift(100);
        Anchor to = Anchor.player(client.getLocalPlayer()).lift(50);
        drawList.createLayer().set(List.of(new DrawItem.Line(from, to, Color.GREEN, 2)));
        drawList.flush();
        WireDrawList.Line line = only(WireDrawList.Line.class);
        assertEquals(WireDrawList.ANCHOR_NPC, line.anchor().kind());
        assertEquals(100, line.anchor().lift());
        assertEquals(WireDrawList.ANCHOR_PLAYER, line.to().kind());
        assertEquals(50, line.to().lift());
        assertEquals(Color.GREEN.getRGB(), line.colour());
        assertEquals(32, line.strokeWidth());
    }

    @Test
    void aTextIsARowOfCharacterImagesEachSentOnce() {
        drawList.setHook(hook);
        DrawFont font = DrawFont.of(FONT, 1);
        Anchor anchor = Anchor.npc(goblin);
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(new DrawItem.Text(anchor, "aba c", font, Color.YELLOW, DrawItem.Text.Effect.OUTLINE,
                DrawItem.Text.Align.LEFT, 0, 0)));
        drawList.flush();

        assertEquals(2, hook.sent.size());
        List<WireSprite> sprites = spritesSent(0);
        assertEquals(3, sprites.size(), "a, b and c once each; the space has no image");
        WireDrawList.Text text = assertInstanceOf(WireDrawList.Text.class,
                ((WireDrawList) hook.sent.get(1)).items().get(0));
        assertEquals(Color.YELLOW.getRGB(), text.colour());
        assertEquals(WireDrawList.EFFECT_OUTLINE, text.effect());
        assertEquals(1, text.effectOffset());
        List<WireDrawList.Glyph> glyphs = text.glyphs();
        assertEquals(4, glyphs.size());
        assertEquals(4, hook.lastList().points());
        assertEquals(glyphs.get(0).atlasX(), glyphs.get(2).atlasX(), "both a's use one image");
        assertEquals(glyphs.get(0).atlasY(), glyphs.get(2).atlasY());
        assertTrue(glyphs.get(0).x() < glyphs.get(1).x() && glyphs.get(1).x() < glyphs.get(2).x()
                && glyphs.get(2).x() < glyphs.get(3).x(), "left to right");
        assertTrue(glyphs.get(0).y() < 0, "above the baseline");
        int advance = font.deviceWidth("a");
        assertEquals(font.deviceWidth("ab"), glyphs.get(2).x() - glyphs.get(0).x(), "the second a follows a and b");
        assertTrue(advance > 0);

        layer.set(List.of(new DrawItem.Text(anchor, "cab", font, Color.YELLOW, DrawItem.Text.Effect.SHADOW,
                DrawItem.Text.Align.LEFT, 0, 0)));
        drawList.flush();
        assertEquals(3, hook.sent.size(), "text made of characters already sent needs no new images");
        assertEquals(WireDrawList.EFFECT_SHADOW, only(WireDrawList.Text.class).effect());
    }

    @Test
    void aTextIsPlacedByItsAlignmentAndOffset() {
        drawList.setHook(hook);
        DrawFont font = DrawFont.of(FONT, 1);
        Anchor anchor = Anchor.npc(goblin);
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(new DrawItem.Text(anchor, "mm", font, Color.WHITE, DrawItem.Text.Effect.NONE,
                DrawItem.Text.Align.LEFT, 0, 0)));
        drawList.flush();
        WireDrawList.Glyph left = only(WireDrawList.Text.class).glyphs().get(0);
        int width = font.deviceWidth("mm");

        layer.set(List.of(DrawItem.Text.label(anchor, "mm", font, Color.WHITE)));
        drawList.flush();
        WireDrawList.Text label = only(WireDrawList.Text.class);
        assertEquals(left.x() - width / 2, label.glyphs().get(0).x(), "centred on the anchor");
        assertEquals(WireDrawList.EFFECT_SHADOW, label.effect());

        layer.set(List.of(new DrawItem.Text(anchor, "mm", font, Color.WHITE, DrawItem.Text.Effect.NONE,
                DrawItem.Text.Align.RIGHT, 10, -15)));
        drawList.flush();
        WireDrawList.Glyph right = only(WireDrawList.Text.class).glyphs().get(0);
        assertEquals(left.x() - width + 10, right.x());
        assertEquals(left.y() - 15, right.y());
    }

    @Test
    void aScaledFontDrawsBiggerCharactersAndMovesOffsetsWithThem() {
        drawList.setHook(hook);
        DrawFont plain = DrawFont.of(FONT, 1);
        DrawFont doubled = DrawFont.of(FONT, 2);
        assertSame(plain, DrawFont.of(FONT, 1), "one font object for a font and scale");
        assertSame(doubled, DrawFont.of(FONT, 1.9987), "a scale a hair off is the same font");
        assertEquals(1.5, DrawFont.of(FONT, 1.53).getScale(), "scales are rounded to eighths");
        assertEquals(1.0, DrawFont.of(FONT, Double.NaN).getScale(), "an unreadable scale is 1");
        assertTrue(doubled.deviceWidth("m") > plain.deviceWidth("m"));
        assertEquals(plain.stringWidth("mmmm"), doubled.stringWidth("mmmm"), 2, "the same width in client pixels");
        assertNull(plain.glyph(' ').image(), "a space draws nothing");
        assertTrue(plain.glyph(' ').advance() > 0);

        Anchor anchor = Anchor.npc(goblin);
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(new DrawItem.Text(anchor, "m", doubled, Color.WHITE, DrawItem.Text.Effect.SHADOW,
                DrawItem.Text.Align.LEFT, 0, 0)));
        drawList.flush();
        WireDrawList.Text at = only(WireDrawList.Text.class);
        assertEquals(2, at.effectOffset(), "one client pixel is two framebuffer pixels");

        layer.set(List.of(new DrawItem.Text(anchor, "m", doubled, Color.WHITE, DrawItem.Text.Effect.SHADOW,
                DrawItem.Text.Align.LEFT, 5, 0)));
        drawList.flush();
        assertEquals(at.glyphs().get(0).x() + 10, only(WireDrawList.Text.class).glyphs().get(0).x());
    }

    @Test
    void aTextOfNothingButSpacesIsLeftOutAndALongOneIsCut() {
        drawList.setHook(hook);
        DrawFont font = DrawFont.of(FONT, 1);
        Anchor anchor = Anchor.npc(goblin);
        DrawLayer layer = drawList.createLayer();
        layer.set(List.of(DrawItem.Text.label(anchor, "   ", font, Color.WHITE), tile(Color.CYAN)));
        drawList.flush();
        only(WireDrawList.TileArea.class);

        layer.set(List.of(DrawItem.Text.label(anchor, "x".repeat(DrawItem.Text.MAX_LENGTH + 40), font, Color.WHITE)));
        drawList.flush();
        assertEquals(DrawItem.Text.MAX_LENGTH, only(WireDrawList.Text.class).glyphs().size());
    }

    @Test
    void pathPointsAndCharactersPastTheCapAreLeftOut() {
        drawList.setHook(hook);
        List<DrawItem.Path.Offset> points = new ArrayList<>();
        for (int i = 0; i < DrawItem.Path.MAX_POINTS; i++) {
            points.add(new DrawItem.Path.Offset(i, 0));
        }
        int fit = WireDrawList.MAX_POINTS / DrawItem.Path.MAX_POINTS;
        List<DrawItem> items = new ArrayList<>();
        for (int i = 0; i < fit + 3; i++) {
            items.add(new DrawItem.Path(Anchor.npc(goblin).offset(i, 0), points, false, Color.CYAN, null, 1));
        }
        drawList.createLayer().set(items);
        drawList.flush();
        assertEquals(fit, hook.lastList().items().size());
        assertEquals(WireDrawList.MAX_POINTS, hook.lastList().points());
    }

    @Test
    void aTileAreaKeepsItsSizeInRange() {
        Anchor anchor = Anchor.npc(goblin);
        assertThrows(IllegalArgumentException.class, () -> new DrawItem.TileArea(anchor, 0, 1, null, null, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new DrawItem.TileArea(anchor, 1, DrawItem.TileArea.MAX_SIZE + 1, null, null, 1));
        assertNotEquals(tile(Color.CYAN), tile(Color.RED));
    }
}
