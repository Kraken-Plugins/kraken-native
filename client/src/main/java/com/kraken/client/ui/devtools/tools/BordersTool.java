package com.kraken.client.ui.devtools.tools;

import com.kraken.api.Client;
import com.kraken.api.GameSession;
import com.kraken.api.Perspective;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.DrawItem;
import com.kraken.api.scene.Scene;
import com.kraken.client.ui.devtools.Category;
import com.kraken.client.ui.devtools.DevTool;
import org.kordamp.ikonli.Ikon;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Draws the borders of the world's grid cells around you on the ground: 8x8 zones or 64x64 map squares. Cells are
 * aligned to world tiles, so the scene's base ({@link Scene#getBaseX()}, {@link Scene#getBaseY()}) places them in the
 * scene.
 */
final class BordersTool extends DevTool<Marks> {
    private static final int RADIUS = 24;

    private final int cell;
    private final Color color;

    private BordersTool(String id, String name, Ikon icon, String description, int cell, Color color) {
        super(id, name, Category.MAP, icon, description);
        this.cell = cell;
        this.color = color;
    }

    /**
     * Zone borders.
     *
     * @param icon the sidebar icon
     * @return the tool
     */
    static BordersTool zones(Ikon icon) {
        return new BordersTool("zoneBorders", "Zone borders", icon, "Outlines the 8x8 zones around you.", 8,
                new Color(240, 200, 80, 200));
    }

    /**
     * Map square borders.
     *
     * @param icon the sidebar icon
     * @return the tool
     */
    static BordersTool mapSquares(Ikon icon) {
        return new BordersTool("mapSquares", "Map squares", icon, "Outlines the 64x64 map squares around you.", 64,
                new Color(90, 200, 240, 220));
    }

    @Override
    public Support overlaySupport() {
        return Support.READY;
    }

    @Override
    protected Marks read(GameSession session) {
        Client client = session.client();
        WorldPoint self = localTile(client);
        Marks.Builder marks = self == null ? null : Marks.Builder.of(client);
        if (marks == null) {
            return null;
        }
        int plane = self.getPlane();
        int x1 = self.getX() - RADIUS;
        int x2 = self.getX() + RADIUS + 1;
        int z1 = self.getY() - RADIUS;
        int z2 = self.getY() + RADIUS + 1;
        for (int x = x1; x <= x2; x++) {
            if (Math.floorMod(x, cell) == 0) {
                line(marks, plane, x, z1, 0, 1, z2 - z1);
            }
        }
        for (int z = z1; z <= z2; z++) {
            if (Math.floorMod(z, cell) == 0) {
                line(marks, plane, x1, z, 1, 0, x2 - x1);
            }
        }
        return marks.build();
    }

    /**
     * Draws a line along tiles' south-west corners, following the ground, over the part of it that lies on the loaded
     * scene.
     *
     * @param marks  the marks to add the line to
     * @param plane  the plane
     * @param worldX the first corner's world x
     * @param worldY the first corner's world y
     * @param stepX  how far each next corner is east, in tiles
     * @param stepY  how far each next corner is north, in tiles
     * @param steps  how many corners follow the first
     */
    private void line(Marks.Builder marks, int plane, int worldX, int worldY, int stepX, int stepY, int steps) {
        int first = 0;
        while (first <= steps && !marks.hasCorner(worldX + first * stepX, worldY + first * stepY)) {
            first++;
        }
        List<DrawItem.Path.Offset> points = new ArrayList<>();
        for (int i = first; i <= steps && marks.hasCorner(worldX + i * stepX, worldY + i * stepY); i++) {
            points.add(new DrawItem.Path.Offset((i - first) * stepX * Perspective.LOCAL_TILE_SIZE,
                    (i - first) * stepY * Perspective.LOCAL_TILE_SIZE));
        }
        if (points.size() >= 2) {
            marks.path(marks.corner(plane, worldX + first * stepX, worldY + first * stepY), points, color);
        }
    }

    @Override
    protected List<DrawItem> sceneItems(Marks marks) {
        return marks.items();
    }
}
