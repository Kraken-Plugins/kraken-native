package com.kraken.client.ui.devtools.tools;

import com.kraken.api.Client;
import com.kraken.api.Perspective;
import com.kraken.api.actor.Actor;
import com.kraken.api.actor.NPC;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.Anchor;
import com.kraken.api.draw.DrawFont;
import com.kraken.api.draw.DrawItem;
import com.kraken.api.scene.WorldView;
import com.kraken.client.ui.overlay.WorldOverlays;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.swing.UIManager;

/**
 * What a tool draws on the scene, worked out on the poll thread: draw list items, each tied to a tile, an NPC or a
 * player. The native hook places them anew in every frame of the game, so they stay on what they mark between two
 * reads of the tool. Immutable. Marks on the screen itself are {@link ScreenMarks}.
 *
 * @param items what to draw, in order
 */
record Marks(List<DrawItem> items) {

    /**
     * Nothing to draw.
     */
    static final Marks NONE = new Marks(List.of());

    /**
     * How far above the ground an actor's label goes (a little over a player's height).
     */
    static final int LABEL_LIFT = 200;

    private static final float STROKE = 1.5f;
    private static final int MARKER = 5;
    private static final int HALF_TILE = Perspective.LOCAL_HALF_TILE_SIZE;
    private static final int MAX_MARKERS = 64;
    private static final Map<MarkerKey, BufferedImage> MARKERS = new ConcurrentHashMap<>();

    /**
     * What one marker image is drawn from.
     *
     * @param stroke its outline, ARGB
     * @param fill   its fill, ARGB
     * @param scale  framebuffer pixels per client pixel
     */
    private record MarkerKey(int stroke, int fill, double scale) {
    }

    /**
     * Copies the items.
     *
     * @param items what to draw, in order
     */
    Marks {
        items = List.copyOf(items);
    }

    /**
     * Collects a tool's marks from one read of the game. A mark whose place can't be worked out is left out.
     */
    static final class Builder {

        private final WorldView view;
        private final int baseX;
        private final int baseY;
        private final int sizeX;
        private final int sizeY;
        private final double scale;
        private final DrawFont font;
        private final int labelDrop;
        private final List<DrawItem> items = new ArrayList<>();

        private Builder(WorldView view, double scale) {
            this.view = view;
            this.baseX = view.getBaseX();
            this.baseY = view.getBaseY();
            this.sizeX = view.getSizeX();
            this.sizeY = view.getSizeY();
            Font label = UIManager.getFont("Label.font");
            this.font = DrawFont.of(label != null ? label : new Font(Font.DIALOG, Font.PLAIN, 12), scale);
            this.scale = font.getScale();
            this.labelDrop = font.getAscent() / 2 - 1;
        }

        /**
         * Reads the top-level scene's base, which the marks are placed against.
         *
         * @param client the client
         * @return a builder, or null if the scene isn't loaded
         */
        static Builder of(Client client) {
            WorldView view = client.getTopLevelWorldView();
            if (view == null || view.getBaseX() < 0 || view.getBaseY() < 0 || view.getSizeX() <= 0
                    || view.getSizeY() <= 0) {
                return null;
            }
            return new Builder(view, WorldOverlays.pixelScale(client));
        }

        /**
         * The top-level world the marks are in.
         *
         * @return the view
         */
        WorldView view() {
            return view;
        }

        /**
         * The centre of a scene tile.
         *
         * @param plane  the plane
         * @param sceneX the scene x
         * @param sceneY the scene y
         * @return the anchor
         */
        Anchor tile(int plane, int sceneX, int sceneY) {
            return Anchor.tile(new WorldPoint(baseX + sceneX, baseY + sceneY, plane));
        }

        /**
         * A tile's south-west corner, by world coordinates.
         *
         * @param plane  the plane
         * @param worldX the tile's world x
         * @param worldY the tile's world y
         * @return the anchor
         */
        Anchor corner(int plane, int worldX, int worldY) {
            return Anchor.tile(new WorldPoint(worldX, worldY, plane)).offset(-HALF_TILE, -HALF_TILE);
        }

        /**
         * Whether a world tile is on the loaded scene, so its south-west corner can anchor a mark.
         *
         * @param worldX the tile's world x
         * @param worldY the tile's world y
         * @return true if it is
         */
        boolean hasCorner(int worldX, int worldY) {
            return worldX >= baseX && worldX < baseX + sizeX && worldY >= baseY && worldY < baseY + sizeY;
        }

        /**
         * Where an actor is drawn, following it as it moves.
         *
         * @param actor the actor
         * @return the anchor, or null for an actor that is neither an NPC nor a player
         */
        Anchor actor(Actor actor) {
            if (actor instanceof NPC npc) {
                return Anchor.npc(npc);
            }
            return actor instanceof Player player ? Anchor.player(player) : null;
        }

        /**
         * A point of the scene on the ground, whatever plane the player is on.
         *
         * @param x the local x
         * @param y the local y (north)
         * @return the anchor, or null if the scene isn't loaded
         */
        Anchor ground(int x, int y) {
            Anchor anchor = Anchor.local(view, x, y, 0);
            return anchor == null ? null : anchor.onAnyPlane();
        }

        /**
         * A point in the air, at a height the client reads directly (a projectile's, say), whatever plane the player
         * is on.
         *
         * @param x the local x
         * @param y the local y (north)
         * @param z the height (more negative is higher)
         * @return the anchor, or null if the scene isn't loaded
         */
        Anchor air(int x, int y, int z) {
            Anchor anchor = ground(x, y);
            return anchor == null ? null : anchor.lift(view.getTileHeight(x, y, view.getPlane()) - z);
        }

        /**
         * Outlines one tile.
         *
         * @param plane  the plane
         * @param sceneX the scene x
         * @param sceneY the scene y
         * @param color  the outline's colour
         * @param fill   the fill's colour, or null for none
         * @return this builder
         */
        Builder outline(int plane, int sceneX, int sceneY, Color color, Color fill) {
            items.add(DrawItem.TileArea.tile(tile(plane, sceneX, sceneY), color, fill, STROKE));
            return this;
        }

        /**
         * Outlines the tiles an actor stands on, centred on where it is drawn.
         *
         * @param actor the actor
         * @param size  its footprint's width and length in tiles
         * @param color the outline's colour
         * @param fill  the fill's colour, or null for none
         * @return this builder
         */
        Builder footprint(Actor actor, int size, Color color, Color fill) {
            Anchor anchor = actor(actor);
            if (anchor != null) {
                int span = Math.max(1, Math.min(size, DrawItem.TileArea.MAX_SIZE));
                items.add(new DrawItem.TileArea(anchor, span, span, color, fill, STROKE));
            }
            return this;
        }

        /**
         * Draws one edge of a tile on the ground.
         *
         * @param plane  the plane
         * @param sceneX the scene x of the tile
         * @param sceneY the scene y of the tile
         * @param side   0 south, 1 east, 2 north, 3 west
         * @param color  the line's colour
         * @return this builder
         */
        Builder edge(int plane, int sceneX, int sceneY, int side, Color color) {
            int[][] corners = {{-HALF_TILE, -HALF_TILE}, {HALF_TILE, -HALF_TILE}, {HALF_TILE, HALF_TILE},
                    {-HALF_TILE, HALF_TILE}};
            int[] from = corners[side & 3];
            int[] to = corners[(side + 1) & 3];
            return path(tile(plane, sceneX, sceneY), List.of(new DrawItem.Path.Offset(from[0], from[1]),
                    new DrawItem.Path.Offset(to[0], to[1])), color);
        }

        /**
         * Draws a line through points on the ground.
         *
         * @param origin the point the others are measured from, or null to draw nothing
         * @param points the points, as shifts from the origin
         * @param color  the line's colour
         * @return this builder
         */
        Builder path(Anchor origin, List<DrawItem.Path.Offset> points, Color color) {
            if (origin != null && points.size() >= 2) {
                items.add(new DrawItem.Path(origin, points, false, color, null, STROKE));
            }
            return this;
        }

        /**
         * Draws a straight line between two anchors.
         *
         * @param from  one end, or null to draw nothing
         * @param to    the other end, or null to draw nothing
         * @param color the line's colour
         * @return this builder
         */
        Builder line(Anchor from, Anchor to, Color color) {
            if (from != null && to != null) {
                items.add(new DrawItem.Line(from, to, color, STROKE));
            }
            return this;
        }

        /**
         * Writes a short text centred on an anchor.
         *
         * @param text  the text; nothing is drawn for null or ""
         * @param at    where, or null to draw nothing
         * @param color the text's colour
         * @return this builder
         */
        Builder label(String text, Anchor at, Color color) {
            return label(text, at, color, 0);
        }

        /**
         * Writes a short text centred on an anchor, moved up the screen.
         *
         * @param text  the text; nothing is drawn for null or ""
         * @param at    where, or null to draw nothing
         * @param color the text's colour
         * @param up    how far above the anchor, in the client's pixels
         * @return this builder
         */
        Builder label(String text, Anchor at, Color color, int up) {
            if (text != null && !text.isEmpty() && at != null) {
                items.add(new DrawItem.Text(at, text, font, color, DrawItem.Text.Effect.SHADOW,
                        DrawItem.Text.Align.CENTER, 0, labelDrop - up));
            }
            return this;
        }

        /**
         * Draws a small diamond on an anchor, the same size whatever the distance.
         *
         * @param at    where, or null to draw nothing
         * @param color the diamond's outline
         * @param fill  its fill
         * @return this builder
         */
        Builder marker(Anchor at, Color color, Color fill) {
            if (at != null) {
                BufferedImage image = markerImage(color, fill, scale);
                items.add(new DrawItem.Sprite(at, image, -image.getWidth() / 2, -image.getHeight() / 2));
            }
            return this;
        }

        /**
         * The marks collected so far.
         *
         * @return the marks
         */
        Marks build() {
            return new Marks(items);
        }
    }

    /**
     * A diamond's image, the same object for the same colours and scale, so the draw list sends it once.
     *
     * @param stroke the outline
     * @param fill   the fill
     * @param scale  framebuffer pixels per client pixel
     * @return the image, in framebuffer pixels
     */
    private static BufferedImage markerImage(Color stroke, Color fill, double scale) {
        MarkerKey key = new MarkerKey(stroke.getRGB(), fill.getRGB(), scale);
        BufferedImage found = MARKERS.get(key);
        if (found != null) {
            return found;
        }
        if (MARKERS.size() >= MAX_MARKERS) {
            MARKERS.clear();
        }
        return MARKERS.computeIfAbsent(key, k -> drawMarker(stroke, fill, scale));
    }

    /**
     * Draws a diamond.
     *
     * @param stroke the outline
     * @param fill   the fill
     * @param scale  framebuffer pixels per client pixel
     * @return the image, in framebuffer pixels
     */
    private static BufferedImage drawMarker(Color stroke, Color fill, double scale) {
        int half = (int) Math.ceil((MARKER + 2) * scale);
        BufferedImage image = new BufferedImage(2 * half + 1, 2 * half + 1, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate(half + 0.5, half + 0.5);
            g.scale(scale, scale);
            Path2D.Float diamond = new Path2D.Float();
            diamond.moveTo(0, -MARKER);
            diamond.lineTo(MARKER, 0);
            diamond.lineTo(0, MARKER);
            diamond.lineTo(-MARKER, 0);
            diamond.closePath();
            g.setColor(fill);
            g.fill(diamond);
            g.setStroke(new BasicStroke(STROKE));
            g.setColor(stroke);
            g.draw(diamond);
        } finally {
            g.dispose();
        }
        return image;
    }
}
