package com.kraken.api.draw;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A font {@link DrawItem.Text} is drawn in. It turns each character into a small white image the first time the
 * character is used; the draw list sends that image to the native hook once and tints it with the text's colour, so
 * a text is a row of images the hook already holds.
 *
 * <p>The font's size is in the client's pixels. The game can draw more framebuffer pixels than that (a scaled
 * interface), so the characters are drawn at the size times that scale and come out sharp. Text is laid out in whole
 * framebuffer pixels, one character after another, without kerning.
 *
 * <p>{@link #of} hands out one font object for each font and scale, so the same text in the same font is the same
 * item from one pass to the next. Scales are rounded to eighths: the ratio of a window's pixels to the client's
 * changes a little with every window size, and each font object draws its characters afresh.
 *
 * <p>Thread-safe.
 */
public final class DrawFont {

    private static final int MAX_FONTS = 32;
    private static final double SCALE_STEPS = 8;
    private static final double MAX_SCALE = 8;
    private static final int PAD = 2;
    private static final Map<Key, DrawFont> FONTS = new ConcurrentHashMap<>();

    private final Font font;
    private final double scale;
    private final Font device;
    private final int ascent;
    private final int descent;
    private final Map<Integer, Glyph> glyphs = new ConcurrentHashMap<>();

    /**
     * What one font object is made from.
     *
     * @param font  the font, sized in the client's pixels
     * @param scale framebuffer pixels per client pixel
     */
    private record Key(Font font, double scale) {
    }

    /**
     * One character as the hook draws it.
     *
     * @param image   the character in white, in framebuffer pixels, or null for a character with nothing to draw
     * @param x       the image's left edge relative to the character's place on the baseline
     * @param y       its top edge relative to the baseline (negative is above)
     * @param advance how far the next character's place is along the baseline
     */
    record Glyph(BufferedImage image, int x, int y, int advance) {
    }

    private DrawFont(Font font, double scale) {
        this.font = font;
        this.scale = scale;
        this.device = font.deriveFont((float) (font.getSize2D() * scale));
        Graphics2D g = scratch(1, 1).createGraphics();
        try {
            FontMetrics metrics = metrics(g);
            this.ascent = metrics.getAscent();
            this.descent = metrics.getDescent();
        } finally {
            g.dispose();
        }
    }

    /**
     * The font object for a font at a scale.
     *
     * @param font  the font, sized in the client's pixels
     * @param scale framebuffer pixels per client pixel, 1 where the game isn't scaled; rounded to the nearest eighth
     * @return the font object, the same one for the same font and rounded scale
     */
    public static DrawFont of(Font font, double scale) {
        double clamped = Double.isFinite(scale) && scale > 0 ? Math.min(scale, MAX_SCALE) : 1;
        double rounded = Math.max(1, Math.round(clamped * SCALE_STEPS)) / SCALE_STEPS;
        Key key = new Key(font, rounded);
        DrawFont found = FONTS.get(key);
        if (found != null) {
            return found;
        }
        if (FONTS.size() >= MAX_FONTS) {
            FONTS.clear();
        }
        return FONTS.computeIfAbsent(key, k -> new DrawFont(k.font(), k.scale()));
    }

    /**
     * The font, sized in the client's pixels.
     *
     * @return the font
     */
    public Font getFont() {
        return font;
    }

    /**
     * How many framebuffer pixels the font draws for each client pixel.
     *
     * @return the scale
     */
    public double getScale() {
        return scale;
    }

    /**
     * How wide a text is.
     *
     * @param text the text
     * @return its width in the client's pixels, rounded up
     */
    public int stringWidth(String text) {
        return (int) Math.ceil(deviceWidth(text) / scale);
    }

    /**
     * How far the font reaches above the baseline.
     *
     * @return the ascent in the client's pixels, rounded up
     */
    public int getAscent() {
        return (int) Math.ceil(ascent / scale);
    }

    /**
     * How wide a text is in framebuffer pixels.
     *
     * @param text the text
     * @return the sum of its characters' advances
     */
    int deviceWidth(String text) {
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            width += glyph(codePoint).advance();
            i += Character.charCount(codePoint);
        }
        return width;
    }

    /**
     * A character's image and place, drawn the first time it is asked for.
     *
     * @param codePoint the character
     * @return the glyph
     */
    Glyph glyph(int codePoint) {
        return glyphs.computeIfAbsent(codePoint, this::draw);
    }

    /**
     * Draws a character in white on a clear image and crops the image to the pixels it touched.
     *
     * @param codePoint the character
     * @return the glyph, without an image if the character touched no pixel
     */
    private Glyph draw(int codePoint) {
        String text = new String(Character.toChars(codePoint));
        Graphics2D probe = scratch(1, 1).createGraphics();
        int advance;
        try {
            advance = metrics(probe).stringWidth(text);
        } finally {
            probe.dispose();
        }
        int width = Math.max(advance, 1) + ascent + descent + 2 * PAD;
        int height = ascent + descent + 2 * PAD;
        int originX = PAD + (ascent + descent) / 2;
        int originY = PAD + ascent;
        BufferedImage cell = scratch(width, height);
        Graphics2D g = cell.createGraphics();
        try {
            metrics(g);
            g.setColor(Color.WHITE);
            g.drawString(text, originX, originY);
        } finally {
            g.dispose();
        }
        int left = width;
        int right = -1;
        int top = height;
        int bottom = -1;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (cell.getRGB(x, y) >>> 24 != 0) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = Math.max(bottom, y);
                }
            }
        }
        if (right < left) {
            return new Glyph(null, 0, 0, advance);
        }
        BufferedImage image = scratch(right - left + 1, bottom - top + 1);
        Graphics2D copy = image.createGraphics();
        try {
            copy.drawImage(cell, -left, -top, null);
        } finally {
            copy.dispose();
        }
        return new Glyph(image, left - originX, top - originY, advance);
    }

    /**
     * Sets the font and the hints overlays draw text with, and measures the font.
     *
     * @param g the graphics to set up
     * @return the font's metrics in framebuffer pixels
     */
    private FontMetrics metrics(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(device);
        return g.getFontMetrics();
    }

    /**
     * A clear image to draw into.
     *
     * @param width  its width
     * @param height its height
     * @return the image
     */
    private static BufferedImage scratch(int width, int height) {
        return new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
    }

    @Override
    public String toString() {
        return "DrawFont[" + font.getFontName() + " " + font.getSize2D() + " x" + scale + "]";
    }
}
