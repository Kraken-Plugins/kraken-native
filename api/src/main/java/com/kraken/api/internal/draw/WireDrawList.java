package com.kraken.api.internal.draw;

import java.util.List;

/**
 * The draw list as the native hook takes it: every plugin's items in order, each with its anchor, and the places in
 * the atlas of the images it draws. Internal: {@code DrawList} builds these and hands them to the {@link DrawHook}.
 *
 * @param items the items
 */
public record WireDrawList(List<Item> items) {

    /**
     * The atlas is this many pixels square.
     */
    public static final int ATLAS_SIZE = 1024;

    /**
     * The atlas's top-left corner, this many pixels square, is white and holds no sprite.
     */
    public static final int ATLAS_WHITE = 4;

    /**
     * The most items the hook takes.
     */
    public static final int MAX_ITEMS = 8192;

    /**
     * The most path points and text glyphs the hook takes, over every item.
     */
    public static final int MAX_POINTS = 65536;

    /**
     * An item's kind: a tile area.
     */
    public static final int TILE_AREA = 0;

    /**
     * An item's kind: a sprite.
     */
    public static final int SPRITE = 1;

    /**
     * An item's kind: a path.
     */
    public static final int PATH = 2;

    /**
     * An item's kind: a line between two anchors.
     */
    public static final int LINE = 3;

    /**
     * An item's kind: a text.
     */
    public static final int TEXT = 4;

    /**
     * An anchor's kind: an NPC's fine position.
     */
    public static final int ANCHOR_NPC = 0;

    /**
     * An anchor's kind: the centre of an NPC's server tile.
     */
    public static final int ANCHOR_NPC_TILE = 1;

    /**
     * An anchor's kind: a player's fine position.
     */
    public static final int ANCHOR_PLAYER = 2;

    /**
     * An anchor's kind: the centre of a player's server tile.
     */
    public static final int ANCHOR_PLAYER_TILE = 3;

    /**
     * An anchor's kind: the centre of a world tile.
     */
    public static final int ANCHOR_TILE = 4;

    /**
     * An anchor's plane when it draws on whatever plane the player is on.
     */
    public static final int ANY_PLANE = 0xff;

    /**
     * A text's effect: none.
     */
    public static final int EFFECT_NONE = 0;

    /**
     * A text's effect: a black copy down and right of it.
     */
    public static final int EFFECT_SHADOW = 1;

    /**
     * A text's effect: black copies above, below, left and right of it.
     */
    public static final int EFFECT_OUTLINE = 2;

    /**
     * Copies the items.
     *
     * @param items the items
     */
    public WireDrawList {
        items = List.copyOf(items);
    }

    /**
     * How many path points and text glyphs the items hold.
     *
     * @return the count the hook holds to {@link #MAX_POINTS}
     */
    public int points() {
        int points = 0;
        for (Item item : items) {
            points += item.points();
        }
        return points;
    }

    /**
     * Where an item sits.
     *
     * @param kind  one of the {@code ANCHOR_} constants
     * @param plane a tile's plane, or {@link #ANY_PLANE}
     * @param id    an actor's index, or a tile's world x
     * @param check an NPC's creation cycle, the low 32 bits of a player's address, or a tile's world y
     * @param dx    the shift east from the anchor, in local units
     * @param dy    the shift north, in local units
     * @param lift  how far above the ground, in local units
     */
    public record Anchor(int kind, int plane, int id, int check, int dx, int dy, int lift) {
    }

    /**
     * One item.
     */
    public sealed interface Item permits TileArea, Sprite, Path, Line, Text {

        /**
         * The item's kind.
         *
         * @return one of {@link #TILE_AREA}, {@link #SPRITE}, {@link #PATH}, {@link #LINE} and {@link #TEXT}
         */
        int kind();

        /**
         * Where the item sits.
         *
         * @return the anchor
         */
        Anchor anchor();

        /**
         * How many path points or text glyphs the item holds.
         *
         * @return the count, 0 for the other kinds
         */
        default int points() {
            return 0;
        }
    }

    /**
     * A rectangle of tiles centred on the anchor.
     *
     * @param anchor      the anchor
     * @param sizeX       the width in tiles
     * @param sizeY       the length in tiles
     * @param stroke      the outline colour, ARGB (0 for none)
     * @param fill        the fill colour, ARGB (0 for none)
     * @param strokeWidth the outline width in sixteenths of a client pixel
     */
    public record TileArea(Anchor anchor, int sizeX, int sizeY, int stroke, int fill, int strokeWidth)
            implements Item {

        @Override
        public int kind() {
            return TILE_AREA;
        }
    }

    /**
     * An image from the atlas, placed at the anchor.
     *
     * @param anchor  the anchor
     * @param atlasX  the image's left edge in the atlas
     * @param atlasY  its top edge in the atlas
     * @param width   its width
     * @param height  its height
     * @param offsetX its left edge relative to the anchor, in framebuffer pixels
     * @param offsetY its top edge relative to the anchor, in framebuffer pixels
     */
    public record Sprite(Anchor anchor, int atlasX, int atlasY, int width, int height, int offsetX, int offsetY)
            implements Item {

        @Override
        public int kind() {
            return SPRITE;
        }
    }

    /**
     * A point of a path.
     *
     * @param dx the shift east from the path's anchor, in local units
     * @param dy the shift north, in local units
     */
    public record Offset(int dx, int dy) {
    }

    /**
     * A line through points on the ground.
     *
     * @param anchor      the anchor the points are measured from
     * @param closed      whether the last point joins the first
     * @param stroke      the line colour, ARGB (0 for none)
     * @param fill        the fill colour of a closed path, ARGB (0 for none)
     * @param strokeWidth the line width in sixteenths of a client pixel
     * @param offsets     the points
     */
    public record Path(Anchor anchor, boolean closed, int stroke, int fill, int strokeWidth, List<Offset> offsets)
            implements Item {

        /**
         * Copies the points.
         *
         * @param anchor      the anchor the points are measured from
         * @param closed      whether the last point joins the first
         * @param stroke      the line colour, ARGB (0 for none)
         * @param fill        the fill colour of a closed path, ARGB (0 for none)
         * @param strokeWidth the line width in sixteenths of a client pixel
         * @param offsets     the points
         */
        public Path {
            offsets = List.copyOf(offsets);
        }

        @Override
        public int kind() {
            return PATH;
        }

        @Override
        public int points() {
            return offsets.size();
        }
    }

    /**
     * A straight line between two anchors.
     *
     * @param anchor      one end
     * @param to          the other end
     * @param colour      the colour, ARGB
     * @param strokeWidth the width in sixteenths of a client pixel
     */
    public record Line(Anchor anchor, Anchor to, int colour, int strokeWidth) implements Item {

        @Override
        public int kind() {
            return LINE;
        }
    }

    /**
     * One character of a text: its image in the atlas and where it goes.
     *
     * @param atlasX the image's left edge in the atlas
     * @param atlasY its top edge in the atlas
     * @param width  its width
     * @param height its height
     * @param x      its left edge relative to the text's place, in framebuffer pixels
     * @param y      its top edge relative to the text's place, in framebuffer pixels
     */
    public record Glyph(int atlasX, int atlasY, int width, int height, int x, int y) {
    }

    /**
     * A row of character images placed at the anchor and tinted.
     *
     * @param anchor       the anchor
     * @param colour       the text colour, ARGB
     * @param effect       one of the {@code EFFECT_} constants
     * @param effectOffset how far the effect's copies sit from the text, in framebuffer pixels
     * @param glyphs       the characters
     */
    public record Text(Anchor anchor, int colour, int effect, int effectOffset, List<Glyph> glyphs) implements Item {

        /**
         * Copies the characters.
         *
         * @param anchor       the anchor
         * @param colour       the text colour, ARGB
         * @param effect       one of the {@code EFFECT_} constants
         * @param effectOffset how far the effect's copies sit from the text, in framebuffer pixels
         * @param glyphs       the characters
         */
        public Text {
            glyphs = List.copyOf(glyphs);
        }

        @Override
        public int kind() {
            return TEXT;
        }

        @Override
        public int points() {
            return glyphs.size();
        }
    }
}
