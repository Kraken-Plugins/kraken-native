package com.kraken.client.ui.overlay;

import com.kraken.api.highlight.HighlightCategory;
import com.kraken.api.highlight.HighlightChannel;
import com.kraken.api.highlight.HighlightConfig;
import com.kraken.api.highlight.HighlightTarget;
import com.kraken.api.highlight.Highlights;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Draws tile marks as the game's own tile highlights: one tile highlight channel per style in use (colour, fill
 * opacity, outline width), taken when a style is first needed and released once no tile uses it. The game draws them
 * in its scene, so they sit under the interface and behind walls, as its own markers do.
 *
 * <p>A channel has one colour, whose alpha is the fill's opacity, so the fill takes the outline's colour at the
 * fill's opacity. A style that finds no free channel is handed back for the caller to draw another way, as every
 * style is on a build whose mapping has no tile highlights.
 *
 * <p>Thread-safe.
 */
final class TileHighlighter {

    /**
     * The widest tile outline the game is asked for.
     */
    static final int MAX_WIDTH = 16;

    private final Highlights highlights;
    private final Map<HighlightConfig, HighlightChannel> channels = new HashMap<>();
    private boolean released;

    /**
     * Channels taken from the client's highlights.
     *
     * @param highlights the client's highlights
     */
    TileHighlighter(Highlights highlights) {
        this.highlights = highlights;
    }

    /**
     * The game's style for a mark.
     *
     * @param mark the mark
     * @return the style, or null for a mark with neither an outline nor a fill
     */
    static HighlightConfig style(TileMark mark) {
        Color stroke = mark.stroke();
        Color fill = mark.fill();
        boolean outlined = stroke != null && stroke.getAlpha() > 0 && mark.strokeWidth() > 0;
        int fillAlpha = fill == null ? 0 : fill.getAlpha();
        if (!outlined && fillAlpha == 0) {
            return null;
        }
        Color hue = outlined ? stroke : fill;
        int width = Math.max(1, Math.min(Math.round(mark.strokeWidth()), MAX_WIDTH));
        // The colour's alpha is the fill's opacity; with no fill it is left opaque, as an outline's colour is
        int alpha = fillAlpha > 0 ? fillAlpha : 255;
        return HighlightConfig.DEFAULT
                .withHighlightColour(new Color(hue.getRed(), hue.getGreen(), hue.getBlue(), alpha))
                .withOutlineWidth(width)
                .withEnableModelOutline(false)
                .withEnableTileOutline(outlined)
                .withEnableTileFill(fillAlpha > 0);
    }

    /**
     * Lights exactly these tiles, each in its style: sets each style's channel to its tiles, taking channels for new
     * styles and releasing those no longer used. Does nothing once {@link #release} has run.
     *
     * @param marks the tiles to light
     * @return the marks left unlit because every tile highlight channel is taken; all of them once released, or if
     * this build has no tile highlights
     */
    synchronized List<TileMark> set(Collection<TileMark> marks) {
        if (released || !highlights.isSupported(HighlightCategory.TILE)) {
            return List.copyOf(marks);
        }
        Map<HighlightConfig, Set<HighlightTarget>> wanted = new LinkedHashMap<>();
        Map<HighlightConfig, List<TileMark>> byStyle = new HashMap<>();
        for (TileMark mark : marks) {
            HighlightConfig style = style(mark);
            if (style != null) {
                wanted.computeIfAbsent(style, s -> new HashSet<>()).add(HighlightTarget.tile(mark.tile()));
                byStyle.computeIfAbsent(style, s -> new ArrayList<>()).add(mark);
            }
        }
        Iterator<Map.Entry<HighlightConfig, HighlightChannel>> held = channels.entrySet().iterator();
        while (held.hasNext()) {
            Map.Entry<HighlightConfig, HighlightChannel> entry = held.next();
            if (!wanted.containsKey(entry.getKey())) {
                entry.getValue().release();
                held.remove();
            }
        }
        List<TileMark> unlit = new ArrayList<>();
        for (Map.Entry<HighlightConfig, Set<HighlightTarget>> entry : wanted.entrySet()) {
            HighlightChannel channel = channels.get(entry.getKey());
            if (channel == null) {
                channel = take(entry.getKey());
            }
            if (channel == null) {
                unlit.addAll(byStyle.get(entry.getKey()));
            } else {
                channel.set(entry.getValue());
            }
        }
        return unlit;
    }

    /**
     * Unlights every tile and gives the channels back.
     */
    synchronized void clear() {
        channels.values().forEach(HighlightChannel::release);
        channels.clear();
    }

    /**
     * Releases every channel for good: later calls light nothing.
     */
    synchronized void release() {
        released = true;
        clear();
    }

    /**
     * The styles that hold a channel now.
     *
     * @return the styles
     */
    synchronized Set<HighlightConfig> styles() {
        return Set.copyOf(channels.keySet());
    }

    /**
     * Takes a tile highlight channel for a style.
     *
     * @param style the style
     * @return the channel, drawing in the style, or null if every tile highlight channel is taken
     */
    private HighlightChannel take(HighlightConfig style) {
        HighlightChannel channel;
        try {
            channel = highlights.channel(HighlightCategory.TILE);
        } catch (IllegalStateException e) {
            return null;
        }
        try {
            channel.configure(style);
        } catch (RuntimeException e) {
            channel.release();
            throw e;
        }
        channels.put(style, channel);
        return channel;
    }
}
