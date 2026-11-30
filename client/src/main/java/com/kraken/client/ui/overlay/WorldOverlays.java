package com.kraken.client.ui.overlay;

import com.google.inject.Inject;
import com.kraken.api.Client;
import com.kraken.api.GameState;
import com.kraken.api.draw.DrawFont;
import com.kraken.client.KrakenConfig;

/**
 * Where plugins draw on the scene: tiles, shapes and labels that belong to a place in the game world rather than to
 * the screen. Each plugin takes a {@link WorldLayer} and hands it what to draw:
 *
 * <ol>
 *   <li>a marked tile ({@link TileMark}) becomes one of the game's own tile highlights, drawn by the game in its
 *       scene;
 *   <li>everything else, and a tile that found no highlight channel, goes to the draw list
 *       ({@code Client.getDrawList()}), which the native hook places anew in every frame from that frame's camera.
 * </ol>
 *
 * <p>Nothing is drawn while the game isn't logged in. The session's injector binds one of these, so plugins inject it.
 */
public final class WorldOverlays {

    private static final int MIN_FONT_SIZE = 6;
    private static final int MAX_FONT_SIZE = 72;

    private final Client client;
    private final KrakenConfig config;

    /**
     * The service for an attached game.
     *
     * @param client the client
     * @param config Kraken's settings, for the font labels are drawn in
     */
    @Inject
    public WorldOverlays(Client client, KrakenConfig config) {
        this.client = client;
        this.config = config;
    }

    /**
     * Takes a layer for a plugin. Close it when the plugin stops.
     *
     * @return the layer, empty
     */
    public WorldLayer createLayer() {
        return new WorldLayer(() -> client.getGameState() == GameState.LOGGED_IN, this::font, client);
    }

    /**
     * The font labels on the scene are drawn in: the overlay font's bold weight at the overlay font size, at the
     * game's pixel scale.
     *
     * @return the font
     */
    public DrawFont font() {
        OverlayFont family = config.overlayFont() == null ? OverlayFont.REGULAR : config.overlayFont();
        int size = Math.max(MIN_FONT_SIZE, Math.min(MAX_FONT_SIZE, config.overlayFontSize()));
        return DrawFont.of(family.dynamic(size), pixelScale(client));
    }

    /**
     * Framebuffer pixels per canvas pixel: how much bigger the game draws than its interface's own pixels.
     *
     * @param client the client
     * @return the scale, 1 if the sizes can't be read
     */
    public static double pixelScale(Client client) {
        int screen = client.getScreenWidth();
        int canvas = client.getCanvasWidth();
        return screen > 0 && canvas > 0 ? (double) screen / canvas : 1;
    }
}
