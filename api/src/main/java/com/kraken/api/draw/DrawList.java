package com.kraken.api.draw;

import com.kraken.api.internal.draw.AtlasPacker;
import com.kraken.api.internal.draw.DrawHook;
import com.kraken.api.internal.draw.WireDrawList;
import com.kraken.api.internal.draw.WireSprite;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Items the client's native hook draws in the game's own frames, each tied to an NPC, a player or a world tile
 * ({@link Anchor}). The hook keeps the items and, in every frame, finds each anchor from the state that frame was
 * drawn with, projects the item with that frame's camera and draws it into the frame. Items move with the camera and
 * with their actor in the same frame, and the game never waits for Java to draw them.
 *
 * <p>Each plugin takes a layer of its own ({@link #createLayer()}); the layers draw in the order they were taken, the
 * shapes of every layer first and the sprites and texts over them. Sprites and the characters of texts go into an
 * atlas of {@value WireDrawList#ATLAS_SIZE} pixels square in the hook, placed the first time an image is used. Space
 * isn't reused while the hook stays connected: once the atlas is full, sprites and texts that don't fit are left out
 * and a warning is logged. The hook takes at most {@value WireDrawList#MAX_ITEMS} items, holding
 * {@value WireDrawList#MAX_POINTS} path points and characters between them; the rest are left out, with a warning.
 *
 * <p>Items are remembered, sent whole whenever the hook (re)connects, and sent again at the end of each pass of the
 * client thread in which they changed ({@link #flush}).
 *
 * <p>Thread-safe.
 */
public final class DrawList {

    private static final Logger log = Logger.getLogger("kraken.api");

    private static final int MAX_SIDE = 0xffff;
    private static final int MAX_OFFSET = Short.MAX_VALUE;
    private static final WireDrawList EMPTY = new WireDrawList(List.of());

    private final List<DrawLayer> layers = new ArrayList<>();
    private final AtlasPacker packer = new AtlasPacker(WireDrawList.ATLAS_SIZE, WireDrawList.ATLAS_WHITE);
    private final Map<BufferedImage, AtlasPacker.Place> placed = new WeakHashMap<>();
    private final Set<String> warned = new HashSet<>();

    private DrawHook hook;
    private WireDrawList sent;
    private boolean dirty;

    /**
     * Takes a new, empty layer for a plugin. Close it when done, which removes its items.
     *
     * @return the layer
     */
    public synchronized DrawLayer createLayer() {
        DrawLayer layer = new DrawLayer(this);
        layers.add(layer);
        return layer;
    }

    /**
     * Takes the connection to a hook that draws the list, or drops it; a new one is sent every sprite and item at
     * once. Internal: {@code GameSession.setDrawHook} calls it.
     *
     * @param hook the connection, or null while there is none
     */
    public void setHook(DrawHook hook) {
        synchronized (this) {
            this.hook = hook;
            forgetSent(true);
        }
        flush();
    }

    /**
     * Sends the sprites the items need and the items, if they changed since they were last sent. Called by the client
     * thread at the end of each pass.
     */
    public void flush() {
        DrawHook target;
        List<WireSprite> sprites = new ArrayList<>();
        WireDrawList wire;
        boolean sendList;
        synchronized (this) {
            if (hook == null || !dirty) {
                return;
            }
            dirty = false;
            wire = build(sprites);
            sendList = !wire.equals(sent);
            if (sprites.isEmpty() && !sendList) {
                return;
            }
            target = hook;
        }
        try {
            if (!sprites.isEmpty()) {
                target.sprites(sprites);
            }
            if (sendList) {
                target.list(wire);
            }
            synchronized (this) {
                if (hook == target) {
                    sent = wire;
                }
            }
        } catch (RuntimeException e) {
            synchronized (this) {
                if (hook == target) {
                    forgetSent(false);
                }
            }
            log.log(Level.FINE, "Could not send the draw list to the native hook", e);
        }
    }

    /**
     * Notes that a layer changed, so the next {@link #flush} sends the items.
     */
    synchronized void changed() {
        dirty = true;
    }

    /**
     * Drops a closed layer, so its items go at the next {@link #flush}.
     *
     * @param closed the layer
     */
    synchronized void closed(DrawLayer closed) {
        layers.remove(closed);
        dirty = true;
    }

    /**
     * The lock every layer changes under.
     *
     * @return the lock
     */
    Object lock() {
        return this;
    }

    /**
     * Forgets what the hook holds, so the next {@link #flush} sends every sprite and item again.
     *
     * @param fresh whether the hook just connected, and so holds no items; otherwise what it holds is unknown and the
     *              items are sent even if there are none
     */
    private void forgetSent(boolean fresh) {
        sent = fresh ? EMPTY : null;
        placed.clear();
        packer.reset();
        dirty = true;
    }

    /**
     * Combines every layer's items into the hook's, placing the images not yet in the atlas.
     *
     * @param sprites receives the images to copy into the atlas before the list is sent
     * @return the items
     */
    private WireDrawList build(List<WireSprite> sprites) {
        List<WireDrawList.Item> items = new ArrayList<>();
        int points = 0;
        for (DrawLayer layer : layers) {
            for (DrawItem item : layer.items()) {
                if (items.size() == WireDrawList.MAX_ITEMS) {
                    warnOnce("More than " + WireDrawList.MAX_ITEMS + " draw list items; the rest aren't drawn");
                    return new WireDrawList(items);
                }
                WireDrawList.Item wire = toWire(item, sprites);
                if (wire == null) {
                    continue;
                }
                if (points + wire.points() > WireDrawList.MAX_POINTS) {
                    warnOnce("More than " + WireDrawList.MAX_POINTS + " draw list path points and characters; the "
                            + "rest aren't drawn");
                    return new WireDrawList(items);
                }
                points += wire.points();
                items.add(wire);
            }
        }
        return new WireDrawList(items);
    }

    /**
     * One item as the hook takes it.
     *
     * @param item    the item
     * @param sprites receives its images the atlas doesn't hold yet
     * @return the item, or null if it draws nothing or an image of it doesn't fit the atlas
     */
    private WireDrawList.Item toWire(DrawItem item, List<WireSprite> sprites) {
        WireDrawList.Anchor anchor = toWire(item.anchor());
        return switch (item) {
            case DrawItem.TileArea area -> new WireDrawList.TileArea(anchor, area.sizeX(), area.sizeY(),
                    argb(area.stroke()), argb(area.fill()), sixteenths(area.strokeWidth()));
            case DrawItem.Path path -> {
                List<WireDrawList.Offset> offsets = new ArrayList<>(path.points().size());
                for (DrawItem.Path.Offset point : path.points()) {
                    offsets.add(new WireDrawList.Offset(point.east(), point.north()));
                }
                yield new WireDrawList.Path(anchor, path.closed(), argb(path.stroke()),
                        path.closed() ? argb(path.fill()) : 0, sixteenths(path.strokeWidth()), offsets);
            }
            case DrawItem.Line line -> new WireDrawList.Line(anchor, toWire(line.to()), argb(line.colour()),
                    sixteenths(line.width()));
            case DrawItem.Sprite sprite -> {
                BufferedImage image = sprite.image();
                AtlasPacker.Place place = place(image, sprites);
                yield place == null ? null : new WireDrawList.Sprite(anchor, place.x(), place.y(), image.getWidth(),
                        image.getHeight(), offset(sprite.offsetX()), offset(sprite.offsetY()));
            }
            case DrawItem.Text text -> toWire(text, anchor, sprites);
        };
    }

    /**
     * A text as the hook takes it: its characters' images, laid out along the baseline from where its alignment and
     * offset put its first one.
     *
     * @param text    the text
     * @param anchor  its anchor
     * @param sprites receives the character images the atlas doesn't hold yet
     * @return the text, or null if none of its characters draws anything or one doesn't fit the atlas
     */
    private WireDrawList.Text toWire(DrawItem.Text text, WireDrawList.Anchor anchor, List<WireSprite> sprites) {
        DrawFont font = text.font();
        double scale = font.getScale();
        String shown = text.text();
        if (shown.codePointCount(0, shown.length()) > DrawItem.Text.MAX_LENGTH) {
            shown = shown.substring(0, shown.offsetByCodePoints(0, DrawItem.Text.MAX_LENGTH));
        }
        int x = (int) Math.round(text.offsetX() * scale);
        if (text.align() == DrawItem.Text.Align.CENTER) {
            x -= font.deviceWidth(shown) / 2;
        } else if (text.align() == DrawItem.Text.Align.RIGHT) {
            x -= font.deviceWidth(shown);
        }
        int y = (int) Math.round(text.offsetY() * scale);
        List<WireDrawList.Glyph> glyphs = new ArrayList<>(shown.length());
        for (int i = 0; i < shown.length(); ) {
            int codePoint = shown.codePointAt(i);
            i += Character.charCount(codePoint);
            DrawFont.Glyph glyph = font.glyph(codePoint);
            BufferedImage image = glyph.image();
            if (image != null) {
                AtlasPacker.Place place = place(image, sprites);
                if (place == null) {
                    return null;
                }
                glyphs.add(new WireDrawList.Glyph(place.x(), place.y(), image.getWidth(), image.getHeight(),
                        offset(x + glyph.x()), offset(y + glyph.y())));
            }
            x += glyph.advance();
        }
        if (glyphs.isEmpty()) {
            return null;
        }
        int effect = switch (text.effect()) {
            case NONE -> WireDrawList.EFFECT_NONE;
            case SHADOW -> WireDrawList.EFFECT_SHADOW;
            case OUTLINE -> WireDrawList.EFFECT_OUTLINE;
        };
        int effectOffset = (int) Math.max(1, Math.min(Math.round(scale), 255));
        return new WireDrawList.Text(anchor, argb(text.colour()), effect, effectOffset, glyphs);
    }

    /**
     * An anchor as the hook takes it.
     *
     * @param anchor the anchor
     * @return its wire form
     */
    private static WireDrawList.Anchor toWire(Anchor anchor) {
        int kind = switch (anchor.kind()) {
            case NPC -> WireDrawList.ANCHOR_NPC;
            case NPC_TILE -> WireDrawList.ANCHOR_NPC_TILE;
            case PLAYER -> WireDrawList.ANCHOR_PLAYER;
            case PLAYER_TILE -> WireDrawList.ANCHOR_PLAYER_TILE;
            case TILE -> WireDrawList.ANCHOR_TILE;
        };
        int plane = anchor.plane() < 0 || anchor.plane() >= WireDrawList.ANY_PLANE ? WireDrawList.ANY_PLANE
                : anchor.plane();
        return new WireDrawList.Anchor(kind, plane, anchor.id(), anchor.check(), anchor.dx(), anchor.dy(),
                anchor.lift());
    }

    /**
     * Where an image is in the atlas, placing it (and queueing its pixels) the first time.
     *
     * @param image   the image
     * @param sprites receives its pixels when it is placed now
     * @return its place, or null if the atlas has no room for it
     */
    private AtlasPacker.Place place(BufferedImage image, List<WireSprite> sprites) {
        AtlasPacker.Place place = placed.get(image);
        if (place != null) {
            return place;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        place = packer.place(width, height);
        if (place == null) {
            warnOnce("The draw list's sprite atlas is full; new sprites and characters aren't drawn until the native "
                    + "hook reconnects");
            return null;
        }
        placed.put(image, place);
        sprites.add(new WireSprite(place.x(), place.y(), width, height, premultiplied(image)));
        return place;
    }

    /**
     * An image's pixels as premultiplied ARGB, top row first.
     *
     * @param image the image
     * @return the pixels
     */
    static int[] premultiplied(BufferedImage image) {
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            int alpha = p >>> 24;
            if (alpha == 255) {
                continue;
            }
            int red = ((p >> 16 & 0xff) * alpha + 127) / 255;
            int green = ((p >> 8 & 0xff) * alpha + 127) / 255;
            int blue = ((p & 0xff) * alpha + 127) / 255;
            pixels[i] = alpha << 24 | red << 16 | green << 8 | blue;
        }
        return pixels;
    }

    /**
     * A colour as ARGB, 0 for none.
     *
     * @param colour the colour, or null
     * @return its ARGB value
     */
    private static int argb(Color colour) {
        return colour == null ? 0 : colour.getRGB();
    }

    /**
     * A line width as the hook takes it.
     *
     * @param width the width in the client's pixels
     * @return the width in sixteenths of a pixel, held to what the hook's field takes
     */
    private static int sixteenths(float width) {
        return Math.round(Math.max(0, Math.min(width * 16, MAX_SIDE)));
    }

    /**
     * A pixel offset held to what the hook's field takes.
     *
     * @param offset the offset
     * @return the offset, no further than 32767 either way
     */
    private static int offset(int offset) {
        return Math.max(-MAX_OFFSET, Math.min(offset, MAX_OFFSET));
    }

    /**
     * Logs a warning the first time it comes up.
     *
     * @param message the warning
     */
    private void warnOnce(String message) {
        if (warned.add(message)) {
            log.warning(message);
        }
    }
}
