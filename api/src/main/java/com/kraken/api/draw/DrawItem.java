package com.kraken.api.draw;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Objects;

/**
 * Something a {@link DrawLayer} draws in the game's frame, tied to an {@link Anchor}. Shapes ({@link TileArea},
 * {@link Path}, {@link Line}) are drawn first, in the order given, then the {@link Sprite}s and {@link Text}s over
 * them.
 */
public sealed interface DrawItem permits DrawItem.TileArea, DrawItem.Path, DrawItem.Line, DrawItem.Sprite,
        DrawItem.Text {

    /**
     * The anchor the item follows.
     *
     * @return the anchor
     */
    Anchor anchor();

    /**
     * A rectangle of tiles centred on the anchor, its corners following the ground: an outline, then a fill over it.
     * Nothing is drawn while a corner is behind the camera.
     *
     * @param anchor      the area's centre
     * @param sizeX       its width in tiles, 1 to 64
     * @param sizeY       its length in tiles, 1 to 64
     * @param stroke      the outline's colour, or null for no outline
     * @param fill        the fill's colour, or null for no fill
     * @param strokeWidth the outline's width in the client's pixels
     */
    record TileArea(Anchor anchor, int sizeX, int sizeY, Color stroke, Color fill, float strokeWidth)
            implements DrawItem {

        /**
         * The widest a tile area can be, in tiles.
         */
        public static final int MAX_SIZE = 64;

        /**
         * Checks the anchor and the size.
         *
         * @param anchor      the area's centre
         * @param sizeX       its width in tiles, 1 to 64
         * @param sizeY       its length in tiles, 1 to 64
         * @param stroke      the outline's colour, or null for no outline
         * @param fill        the fill's colour, or null for no fill
         * @param strokeWidth the outline's width in the client's pixels
         */
        public TileArea {
            Objects.requireNonNull(anchor, "anchor");
            if (sizeX < 1 || sizeX > MAX_SIZE || sizeY < 1 || sizeY > MAX_SIZE) {
                throw new IllegalArgumentException("Tile area size " + sizeX + "x" + sizeY + " outside 1 to "
                        + MAX_SIZE);
            }
        }

        /**
         * One tile, centred on the anchor.
         *
         * @param anchor      the tile's centre
         * @param stroke      the outline's colour, or null for no outline
         * @param fill        the fill's colour, or null for no fill
         * @param strokeWidth the outline's width in the client's pixels
         * @return the tile
         */
        public static TileArea tile(Anchor anchor, Color stroke, Color fill, float strokeWidth) {
            return new TileArea(anchor, 1, 1, stroke, fill, strokeWidth);
        }
    }

    /**
     * A line through points on the ground, each given by its shift from the anchor and following the ground under it.
     * An open path is cut where it passes behind the camera. A closed path joins its last point to its first, can be
     * filled if it is convex, and isn't drawn while any of its points is behind the camera.
     *
     * @param anchor      the point the others are measured from
     * @param points      the points, 2 to 256 of them, in the order the line runs
     * @param closed      whether the last point joins the first
     * @param stroke      the line's colour, or null for no line
     * @param fill        the fill's colour for a closed, convex path, or null for no fill
     * @param strokeWidth the line's width in the client's pixels
     */
    record Path(Anchor anchor, List<Offset> points, boolean closed, Color stroke, Color fill, float strokeWidth)
            implements DrawItem {

        /**
         * The most points a path can have.
         */
        public static final int MAX_POINTS = 256;

        /**
         * A point of a path: its shift from the anchor along the ground.
         *
         * @param east  local units east
         * @param north local units north
         */
        public record Offset(int east, int north) {
        }

        /**
         * Checks the anchor and the points, and copies them.
         *
         * @param anchor      the point the others are measured from
         * @param points      the points, 2 to 256 of them, in the order the line runs
         * @param closed      whether the last point joins the first
         * @param stroke      the line's colour, or null for no line
         * @param fill        the fill's colour for a closed, convex path, or null for no fill
         * @param strokeWidth the line's width in the client's pixels
         */
        public Path {
            Objects.requireNonNull(anchor, "anchor");
            points = List.copyOf(points);
            if (points.size() < 2 || points.size() > MAX_POINTS) {
                throw new IllegalArgumentException("A path of " + points.size() + " points, outside 2 to "
                        + MAX_POINTS);
            }
        }
    }

    /**
     * A straight line between two anchors, cut where it passes behind the camera. Each end sits on the ground under
     * its anchor, raised by the anchor's lift.
     *
     * @param anchor one end
     * @param to     the other end
     * @param colour the line's colour
     * @param width  the line's width in the client's pixels
     */
    record Line(Anchor anchor, Anchor to, Color colour, float width) implements DrawItem {

        /**
         * Checks the ends and the colour.
         *
         * @param anchor one end
         * @param to     the other end
         * @param colour the line's colour
         * @param width  the line's width in the client's pixels
         */
        public Line {
            Objects.requireNonNull(anchor, "anchor");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(colour, "colour");
        }
    }

    /**
     * An image drawn at the anchor's place on the screen, pixel for pixel. The image is in framebuffer pixels and is
     * matched by identity: hand over the same image object for the same picture, and don't change it afterwards.
     *
     * @param anchor  where the image is placed
     * @param image   the image
     * @param offsetX the image's left edge relative to the anchor, in framebuffer pixels
     * @param offsetY its top edge relative to the anchor, in framebuffer pixels
     */
    record Sprite(Anchor anchor, BufferedImage image, int offsetX, int offsetY) implements DrawItem {

        /**
         * Checks the anchor and the image.
         *
         * @param anchor  where the image is placed
         * @param image   the image
         * @param offsetX the image's left edge relative to the anchor, in framebuffer pixels
         * @param offsetY its top edge relative to the anchor, in framebuffer pixels
         */
        public Sprite {
            Objects.requireNonNull(anchor, "anchor");
            Objects.requireNonNull(image, "image");
        }
    }

    /**
     * A line of text drawn at the anchor's place on the screen, at a fixed size whatever the distance. Its characters
     * come from the font's glyph images, each sent to the hook once, so text that changes costs no more than text
     * that doesn't.
     *
     * @param anchor  where the text is placed
     * @param text    the text
     * @param font    the font
     * @param colour  the text's colour
     * @param effect  what is drawn behind the text so it reads over the game
     * @param align   which point of the baseline sits on the anchor
     * @param offsetX how far right of the anchor that point goes, in the client's pixels
     * @param offsetY how far below the anchor the baseline goes, in the client's pixels
     */
    record Text(Anchor anchor, String text, DrawFont font, Color colour, Effect effect, Align align, int offsetX,
                int offsetY) implements DrawItem {

        /**
         * The most characters of a text that are drawn.
         */
        public static final int MAX_LENGTH = 256;

        /**
         * What is drawn behind a text.
         */
        public enum Effect {
            /**
             * Nothing.
             */
            NONE,
            /**
             * The text in black, one client pixel down and right.
             */
            SHADOW,
            /**
             * The text in black, one client pixel up, down, left and right.
             */
            OUTLINE
        }

        /**
         * Which point of a text's baseline sits on its anchor.
         */
        public enum Align {
            /**
             * The baseline's left end.
             */
            LEFT,
            /**
             * The baseline's middle.
             */
            CENTER,
            /**
             * The baseline's right end.
             */
            RIGHT
        }

        /**
         * Checks that nothing is missing.
         *
         * @param anchor  where the text is placed
         * @param text    the text
         * @param font    the font
         * @param colour  the text's colour
         * @param effect  what is drawn behind the text so it reads over the game
         * @param align   which point of the baseline sits on the anchor
         * @param offsetX how far right of the anchor that point goes, in the client's pixels
         * @param offsetY how far below the anchor the baseline goes, in the client's pixels
         */
        public Text {
            Objects.requireNonNull(anchor, "anchor");
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(font, "font");
            Objects.requireNonNull(colour, "colour");
            Objects.requireNonNull(effect, "effect");
            Objects.requireNonNull(align, "align");
        }

        /**
         * A label: text centred on the anchor with its baseline there and a shadow behind it.
         *
         * @param anchor where the middle of the baseline goes
         * @param text   the text
         * @param font   the font
         * @param colour the text's colour
         * @return the label
         */
        public static Text label(Anchor anchor, String text, DrawFont font, Color colour) {
            return new Text(anchor, text, font, colour, Effect.SHADOW, Align.CENTER, 0, 0);
        }
    }
}
