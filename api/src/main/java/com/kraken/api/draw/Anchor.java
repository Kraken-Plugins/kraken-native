package com.kraken.api.draw;

import com.kraken.api.Client;
import com.kraken.api.actor.NPC;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.LocalPoint;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.scene.WorldView;

import java.util.Objects;

/**
 * Where a {@link DrawItem} sits in the scene. The client's native hook finds the anchor anew in every frame, from the
 * state that frame was drawn with, so an item moves with its actor and the camera in the same frame.
 *
 * <p>An anchor is an NPC, a player or a world tile. An actor is named by its index and something that tells it apart
 * from another actor taking that index later: once the actor is gone, its items draw nothing. A tile is named by its
 * world coordinates, so its items stay put when the scene is rebuilt around another base, and draw only while the
 * player is on the tile's plane. Actors and tiles are found in the top-level world.
 *
 * <p>The point can be shifted along the ground ({@link #offset}) and raised above it ({@link #lift}), both in local
 * units (128 to a tile).
 *
 * @param kind  what the anchor follows
 * @param id    an actor's index, or a tile's world x
 * @param check an NPC's creation cycle, the low 32 bits of a player's address, or a tile's world y
 * @param plane a tile's plane, {@link #ANY_PLANE} for an actor
 * @param dx    the shift east, in local units
 * @param dy    the shift north, in local units
 * @param lift  how far above the ground, in local units
 */
public record Anchor(Kind kind, int id, int check, int plane, int dx, int dy, int lift) {

    /**
     * The plane of an anchor that draws whatever plane the player is on.
     */
    public static final int ANY_PLANE = -1;

    private static final int LOCAL_TILE = 128;
    private static final int LOCAL_HALF_TILE = 64;

    /**
     * What an anchor follows.
     */
    public enum Kind {
        /**
         * Where an NPC is drawn: the centre of its footprint, moving smoothly between tiles.
         */
        NPC,
        /**
         * The centre of the tile the server put an NPC on (its south-west tile for a large NPC), which moves a tile at
         * a time.
         */
        NPC_TILE,
        /**
         * Where a player is drawn, moving smoothly between tiles.
         */
        PLAYER,
        /**
         * The centre of the tile the server put a player on, which moves a tile at a time.
         */
        PLAYER_TILE,
        /**
         * The centre of a world tile.
         */
        TILE
    }

    /**
     * Checks the kind.
     *
     * @param kind  what the anchor follows
     * @param id    an actor's index, or a tile's world x
     * @param check an NPC's creation cycle, the low 32 bits of a player's address, or a tile's world y
     * @param plane a tile's plane, {@link #ANY_PLANE} for an actor
     * @param dx    the shift east, in local units
     * @param dy    the shift north, in local units
     * @param lift  how far above the ground, in local units
     */
    public Anchor {
        Objects.requireNonNull(kind, "kind");
    }

    /**
     * Follows where an NPC is drawn: the centre of its footprint, on the ground.
     *
     * @param npc the NPC
     * @return the anchor
     */
    public static Anchor npc(NPC npc) {
        return new Anchor(Kind.NPC, npc.getIndex(), npc.getSpawnCycle(), ANY_PLANE, 0, 0, 0);
    }

    /**
     * Follows the tile the server put an NPC on: the centre of that tile (the south-west tile of a large NPC), on the
     * ground.
     *
     * @param npc the NPC
     * @return the anchor
     */
    public static Anchor npcTile(NPC npc) {
        return new Anchor(Kind.NPC_TILE, npc.getIndex(), npc.getSpawnCycle(), ANY_PLANE, 0, 0, 0);
    }

    /**
     * Follows where a player is drawn, on the ground.
     *
     * @param player the player
     * @return the anchor; it draws nothing if the player is already gone
     */
    public static Anchor player(Player player) {
        return new Anchor(Kind.PLAYER, player.getId(), (int) player.getAddress(), ANY_PLANE, 0, 0, 0);
    }

    /**
     * Follows the tile the server put a player on: the centre of that tile, on the ground.
     *
     * @param player the player
     * @return the anchor; it draws nothing if the player is already gone
     */
    public static Anchor playerTile(Player player) {
        return new Anchor(Kind.PLAYER_TILE, player.getId(), (int) player.getAddress(), ANY_PLANE, 0, 0, 0);
    }

    /**
     * Sits on the centre of a world tile, on the ground, while the player is on its plane.
     *
     * @param tile the tile
     * @return the anchor
     */
    public static Anchor tile(WorldPoint tile) {
        return new Anchor(Kind.TILE, tile.getX(), tile.getY(), tile.getPlane(), 0, 0, 0);
    }

    /**
     * Sits on a point of the top-level scene, on the ground, while the player is on a plane. The point is kept as its
     * world tile and its place within the tile, so it stays put when the scene is rebuilt.
     *
     * @param client the client, whose scene the point is in
     * @param point  the point, in local units
     * @param plane  the plane
     * @return the anchor, or null if the scene isn't loaded
     */
    public static Anchor local(Client client, LocalPoint point, int plane) {
        return local(client.getTopLevelWorldView(), point.getX(), point.getY(), plane);
    }

    /**
     * Sits on a position of the top-level scene, on the ground, while the player is on a plane. The position is kept
     * as its world tile and its place within the tile, so it stays put when the scene is rebuilt.
     *
     * @param view  the top-level world view
     * @param x     the local x
     * @param y     the local y
     * @param plane the plane
     * @return the anchor, or null if the scene isn't loaded
     */
    public static Anchor local(WorldView view, int x, int y, int plane) {
        if (view == null || view.getBaseX() < 0 || view.getBaseY() < 0) {
            return null;
        }
        WorldPoint tile = new WorldPoint(view.getBaseX() + Math.floorDiv(x, LOCAL_TILE),
                view.getBaseY() + Math.floorDiv(y, LOCAL_TILE), plane);
        return tile(tile).offset(Math.floorMod(x, LOCAL_TILE) - LOCAL_HALF_TILE,
                Math.floorMod(y, LOCAL_TILE) - LOCAL_HALF_TILE);
    }

    /**
     * The same anchor shifted along the ground.
     *
     * @param east  local units east
     * @param north local units north
     * @return the shifted anchor
     */
    public Anchor offset(int east, int north) {
        return new Anchor(kind, id, check, plane, dx + east, dy + north, lift);
    }

    /**
     * The same anchor raised above the ground.
     *
     * @param height local units up
     * @return the raised anchor
     */
    public Anchor lift(int height) {
        return new Anchor(kind, id, check, plane, dx, dy, lift + height);
    }

    /**
     * The same anchor drawn whatever plane the player is on. Only a tile has a plane to drop.
     *
     * @return the anchor without its plane
     */
    public Anchor onAnyPlane() {
        return new Anchor(kind, id, check, ANY_PLANE, dx, dy, lift);
    }
}
