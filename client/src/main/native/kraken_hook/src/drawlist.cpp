#include "drawlist.h"

#include <windows.h>

#include <algorithm>
#include <atomic>
#include <climits>
#include <cmath>
#include <utility>

#include "calls.h"
#include "core/memory.h"
#include "frames.h"
#include "protocol.h"

namespace kraken::drawlist {
namespace {

using memory::readI32;
using memory::readU64;
using memory::safeRead;

constexpr uint32_t NONE = 0xffffffffu;   // an offset the mapping lacks
constexpr uint64_t MAX_BUCKETS = 1u << 20;
constexpr int MAX_CHAIN = 4096;          // nodes followed along one bucket's chain
constexpr int SLOTS = 4;                 // batches waiting for their present
constexpr int32_t MAX_SCENE = 4096;      // tiles a scene can span; more reads as corrupt
constexpr int32_t MAX_SCREEN = 16384;    // pixels a window or canvas can span
constexpr uint16_t MAX_TILE_SPAN = 64;   // tiles a tile area can span
constexpr int64_t MAX_LOCAL = 1 << 21;   // local units a point can lie from the scene's corner, either way
constexpr float FILL_HALF_WIDTH = 1.0e6f; // a half width no fill pixel is near the edge of
constexpr float MITER_LIMIT = 4.0f;
constexpr float NEAR_DEPTH = 50.0f;      // lines are cut this far in front of the camera, in local units
constexpr float WHITE_UV = (DRAW_ATLAS_WHITE / 2.0f) / DRAW_ATLAS_SIZE; // the middle of the white corner
constexpr size_t ATLAS_ROW = DRAW_ATLAS_SIZE * 4;
constexpr uint32_t OPAQUE_WHITE = 0xffffffffu;

/**
 * Where the client keeps what the items are resolved against, from the handshake, in the block's
 * order (NativeProtocol.DRAW_OFFSETS). Byte offsets.
 */
struct Layout {
    uint32_t topLevelWorld;  // Client: the top-level World*
    uint32_t scene;          // World: its Scene*
    uint32_t plane;          // World: the level the player is on
    uint32_t width;          // World: the scene's size in tiles, as the API bounds points
    uint32_t height;
    uint32_t npcs;           // World: hash map of index -> Npc*
    uint32_t mapBuckets;     // eastl hash map: the bucket array and its length
    uint32_t mapBucketCount;
    uint32_t nodeKey;        // a hash map node's key, value pointer and next node
    uint32_t nodeValue;
    uint32_t nodeNext;
    uint32_t spawnCycle;     // Npc: the cycle it was created on, which tells two NPCs at one index apart
    uint32_t fineX;          // Actor: its position in local units
    uint32_t fineZ;
    uint32_t pathX;          // Actor: its route's scene tiles; the first is the tile the server put it on
    uint32_t pathZ;
    uint32_t sizeX;          // Scene: its size in tiles, as the ground heights are laid out
    uint32_t sizeZ;
    uint32_t tileSettings;   // Scene: the tile flag bytes, a pointer
    uint32_t heights;        // Scene: the corner heights, a pointer
    uint32_t cameraTrig;     // Scene: sin and cos of the camera's pitch and yaw, four floats
    uint32_t cameraPos;      // Client: the camera's eye, three int32 (x, height, north)
    uint32_t scale;          // Client: the projection scale
    uint32_t renderer;       // Client: the Renderer*
    uint32_t viewport;       // Renderer: the viewport, inline
    uint32_t centerX;        // Viewport: its centre and offset in window pixels
    uint32_t centerY;
    uint32_t offsetX;
    uint32_t offsetY;
    uint32_t canvasWidth;    // Renderer: the canvas (the client's UI pixels) and the window
    uint32_t canvasHeight;
    uint32_t screenWidth;
    uint32_t screenHeight;
    uint32_t players;        // World: hash map of index -> Player*
    uint32_t baseX;          // World: the world tile of the scene's south-west corner
    uint32_t baseZ;
};

/**
 * Where an item sits: an actor by its index and what tells it apart from a later one at that index
 * (an NPC's creation cycle, the low half of a player's address), or a world tile and its plane.
 */
struct Anchor {
    uint8_t kind = 0;
    uint8_t plane = ANCHOR_ANY_PLANE;
    int32_t id = 0;
    int32_t check = 0;
    int32_t dx = 0;          // the shift from the anchor in local units
    int32_t dy = 0;
    int32_t lift = 0;        // how far above the ground, in local units
};

/**
 * One item of a DRAW_LIST command. A path's points and a text's glyphs are in the list's own arrays,
 * count of them from first on.
 */
struct Item {
    uint8_t kind = 0;
    Anchor anchor;
    Anchor to;               // DRAW_LINE: the other end
    uint16_t sizeX = 0;      // DRAW_TILE_AREA: the area in tiles
    uint16_t sizeY = 0;
    uint32_t stroke = 0;     // a shape's line colour, or a text's colour, ARGB
    uint32_t fill = 0;       // a shape's fill colour, ARGB
    uint16_t strokeWidth = 0;
    uint16_t atlasX = 0;     // DRAW_SPRITE: the sprite's place in the atlas and its offset from the anchor
    uint16_t atlasY = 0;
    uint16_t atlasW = 0;
    uint16_t atlasH = 0;
    int16_t offsetX = 0;
    int16_t offsetY = 0;
    uint8_t closed = 0;      // DRAW_PATH: whether the last point joins the first
    uint8_t effect = 0;      // DRAW_TEXT: what is drawn behind it, and how far from it
    uint8_t effectOffset = 0;
    uint32_t first = 0;
    uint32_t count = 0;
};

/**
 * A point of a path: its shift from the path's anchor in local units.
 */
struct PathPoint {
    int32_t dx;
    int32_t dy;
};

/**
 * One character of a text: its image in the atlas and its place relative to the text's anchor, in
 * framebuffer pixels.
 */
struct Glyph {
    uint16_t atlasX;
    uint16_t atlasY;
    uint16_t width;
    uint16_t height;
    int16_t x;
    int16_t y;
};

/**
 * The items a DRAW_LIST sent, and the atlas version its sprites and glyphs need.
 */
struct List {
    std::vector<Item> items;
    std::vector<PathPoint> points;
    std::vector<Glyph> glyphs;
    uint32_t atlasVersion = 0;
};

/**
 * The camera a frame was recorded with: the eye, the sines and cosines of its pitch and yaw, the
 * projection scale and the viewport's centre, as Client.getCameraProjection reads them.
 */
struct Camera {
    float eyeX;
    float eyeY;
    float eyeZ;
    float sinPitch;
    float cosPitch;
    float sinYaw;
    float cosYaw;
    float scale;
    float centerX;
    float centerY;
    uint32_t screenWidth;
    uint32_t screenHeight;
    float windowPerCanvas;
};

/**
 * The top-level world's scene as the ground lookup needs it, and the world tile of its corner.
 */
struct Ground {
    uint64_t scene;
    uint64_t heights;
    uint64_t settings;
    int32_t sizeX;
    int32_t sizeZ;
    int32_t width;
    int32_t height;
    int32_t plane;
    int32_t baseX;
    int32_t baseZ;
};

/**
 * A point on the screen in window pixels.
 */
struct ScreenPoint {
    float x;
    float y;
};

/**
 * A point as the camera sees it: across, down and away from the eye, in local units.
 */
struct ViewPoint {
    float right;
    float down;
    float depth;
};

/**
 * The actor the last anchor named, so items sharing an actor look it up once.
 */
struct ActorCache {
    bool valid = false;
    bool player = false;
    int32_t id = 0;
    int32_t check = 0;
    uint64_t actor = 0;
};

Layout g_layout;                  // written once, before g_ready
std::atomic<bool> g_ready{false};

// The list the last command (or a clear) sent, until the game thread takes it.
SRWLOCK g_pendingLock = SRWLOCK_INIT;
List g_pending;                   // guarded by g_pendingLock
std::atomic<bool> g_hasPending{false};

// Game thread only.
List g_list;
Batch g_build;
std::vector<ScreenPoint> g_points; // a path's points on the screen, and the two sides of its stroke
std::vector<ScreenPoint> g_inner;
std::vector<ScreenPoint> g_outer;
std::vector<ViewPoint> g_view;

// Batches waiting for their present; seq 0 marks a slot empty or taken.
SRWLOCK g_slotLock = SRWLOCK_INIT;
Batch g_slots[SLOTS];             // guarded by g_slotLock
uint32_t g_seq = 0;               // guarded by g_slotLock

// The sprite atlas, BGRA, top row first; the rows [g_dirtyTop, g_dirtyBottom) changed since the
// present thread last copied them.
SRWLOCK g_atlasLock = SRWLOCK_INIT;
std::vector<uint8_t> g_atlas;     // guarded by g_atlasLock, as are the three below
uint32_t g_atlasVersion = 0;
uint32_t g_dirtyTop = 0;
uint32_t g_dirtyBottom = 0;

/**
 * Allocates the atlas on first use, clear except for its white corner. Call with g_atlasLock held
 * exclusively.
 */
void ensureAtlas() {
    if (!g_atlas.empty()) {
        return;
    }
    g_atlas.assign(static_cast<size_t>(DRAW_ATLAS_SIZE) * ATLAS_ROW, 0);
    for (uint32_t y = 0; y < DRAW_ATLAS_WHITE; y++) {
        std::fill_n(g_atlas.begin() + static_cast<ptrdiff_t>(y * ATLAS_ROW), DRAW_ATLAS_WHITE * 4, uint8_t{0xff});
    }
    g_dirtyTop = 0;
    g_dirtyBottom = DRAW_ATLAS_SIZE;
}

/**
 * Takes the list a command or a clear left, unless the reader thread holds it right now, in which
 * case the next frame takes it.
 */
void takePending() {
    if (!g_hasPending.load(std::memory_order_acquire) || !TryAcquireSRWLockExclusive(&g_pendingLock)) {
        return;
    }
    g_list = std::move(g_pending);
    g_pending = List{};
    g_hasPending.store(false, std::memory_order_release);
    ReleaseSRWLockExclusive(&g_pendingLock);
}

/**
 * Looks a key up in an eastl hash map, as StructReader.hashGet does.
 *
 * @param map the hash map object
 * @param key the key
 * @return the value pointer, or 0 if the key is absent or the map looks corrupt
 */
uint64_t hashGet(uint64_t map, int32_t key) {
    const Layout &l = g_layout;
    uint64_t buckets = readU64(map + l.mapBuckets, 0);
    uint64_t count = readU64(map + l.mapBucketCount, 0);
    if (buckets == 0 || count == 0 || count > MAX_BUCKETS) {
        return 0;
    }
    uint64_t node = readU64(buckets + static_cast<uint64_t>(static_cast<uint32_t>(key)) % count * 8, 0);
    for (int steps = 0; node != 0 && steps < MAX_CHAIN; steps++) {
        if (readI32(node + l.nodeKey, ~key) == key) {
            return readU64(node + l.nodeValue, 0);
        }
        node = readU64(node + l.nodeNext, 0);
    }
    return 0;
}

/**
 * Reads the camera the frame was recorded with, as Client.getCameraProjection does.
 *
 * @param client the Client*
 * @param scene  the top-level world's Scene*
 * @param c      receives the camera
 * @return false if it can't be read or the window or canvas has no size
 */
bool readCamera(uint64_t client, uint64_t scene, Camera &c) {
    const Layout &l = g_layout;
    int32_t eye[3];
    float trig[4];
    if (!safeRead(client + l.cameraPos, eye, sizeof eye) || !safeRead(scene + l.cameraTrig, trig, sizeof trig)) {
        return false;
    }
    uint64_t renderer = readU64(client + l.renderer, 0);
    if (renderer == 0) {
        return false;
    }
    int32_t screenWidth = readI32(renderer + l.screenWidth, 0);
    int32_t screenHeight = readI32(renderer + l.screenHeight, 0);
    int32_t canvasWidth = readI32(renderer + l.canvasWidth, 0);
    if (screenWidth <= 0 || screenHeight <= 0 || canvasWidth <= 0 || screenWidth > MAX_SCREEN
            || screenHeight > MAX_SCREEN || canvasWidth > MAX_SCREEN) {
        return false;
    }
    uint64_t viewport = renderer + l.viewport;
    c.eyeX = static_cast<float>(eye[0]);
    c.eyeY = static_cast<float>(eye[1]);
    c.eyeZ = static_cast<float>(eye[2]);
    c.sinPitch = trig[0];
    c.cosPitch = trig[1];
    c.sinYaw = trig[2];
    c.cosYaw = trig[3];
    c.scale = static_cast<float>(readI32(client + l.scale, 0));
    c.centerX = static_cast<float>(readI32(viewport + l.centerX, 0) + readI32(viewport + l.offsetX, 0));
    c.centerY = static_cast<float>(readI32(viewport + l.centerY, 0) + readI32(viewport + l.offsetY, 0));
    c.screenWidth = static_cast<uint32_t>(screenWidth);
    c.screenHeight = static_cast<uint32_t>(screenHeight);
    c.windowPerCanvas = static_cast<float>(screenWidth) / static_cast<float>(canvasWidth);
    return true;
}

/**
 * Turns a point of the top-level scene to face the camera, with the first half of
 * CameraProjection.project's arithmetic.
 *
 * @param c      the camera
 * @param x      the local x
 * @param north  the local y (north)
 * @param height the height (more negative is higher)
 * @return the point as the camera sees it
 */
ViewPoint toView(const Camera &c, float x, float north, float height) {
    float dx = x - c.eyeX;
    float dy = height - c.eyeY;
    float dz = north - c.eyeZ;
    float right = c.cosYaw * dx + c.sinYaw * dz;
    float forward = c.cosYaw * dz - c.sinYaw * dx;
    return {right, c.cosPitch * dy - c.sinPitch * forward, c.sinPitch * dy + c.cosPitch * forward};
}

/**
 * Puts a point the camera sees on the screen, with the second half of CameraProjection.project's
 * arithmetic, kept in floats rather than truncated to whole pixels, so a point moves smoothly.
 *
 * @param c   the camera
 * @param v   the point as the camera sees it
 * @param out receives the point in window pixels
 * @return false if the point is at or behind the camera
 */
bool toScreen(const Camera &c, const ViewPoint &v, ScreenPoint &out) {
    if (!(v.depth > 0)) {
        return false;
    }
    out.x = c.scale * v.right / v.depth + c.centerX;
    out.y = c.scale * v.down / v.depth + c.centerY;
    return std::isfinite(out.x) && std::isfinite(out.y);
}

/**
 * Projects a point of the top-level scene.
 *
 * @param c      the camera
 * @param x      the local x
 * @param north  the local y (north)
 * @param height the height (more negative is higher)
 * @param out    receives the point in window pixels
 * @return false if the point is at or behind the camera
 */
bool project(const Camera &c, float x, float north, float height, ScreenPoint &out) {
    return toScreen(c, toView(c, x, north, height), out);
}

/**
 * Reads the top-level world's scene, plane and base tile.
 *
 * @param world the top-level World*
 * @param g     receives the scene
 * @return false if the world has no readable scene
 */
bool readGround(uint64_t world, Ground &g) {
    const Layout &l = g_layout;
    uint64_t scene = readU64(world + l.scene, 0);
    if (scene == 0) {
        return false;
    }
    g.scene = scene;
    g.sizeX = readI32(scene + l.sizeX, 0);
    g.sizeZ = readI32(scene + l.sizeZ, 0);
    g.settings = readU64(scene + l.tileSettings, 0);
    g.heights = readU64(scene + l.heights, 0);
    g.width = readI32(world + l.width, 0);
    g.height = readI32(world + l.height, 0);
    g.plane = readI32(world + l.plane, -1);
    g.baseX = readI32(world + l.baseX, INT_MIN);
    g.baseZ = readI32(world + l.baseZ, INT_MIN);
    return g.heights != 0 && g.sizeX > 0 && g.sizeX <= MAX_SCENE && g.sizeZ > 0 && g.sizeZ <= MAX_SCENE
           && g.width > 0 && g.width <= MAX_SCENE && g.height > 0 && g.height <= MAX_SCENE && g.plane >= 0
           && g.plane <= 3;
}

/**
 * One corner height: the heights are a (levels x (sizeX + 1) x (sizeZ + 1)) int32 array.
 *
 * @param g     the scene
 * @param level the level
 * @param x     the corner's x
 * @param z     the corner's z
 * @return the height, 0 if it can't be read
 */
int32_t cornerHeight(const Ground &g, int32_t level, int32_t x, int32_t z) {
    int64_t index = (static_cast<int64_t>(level) * (g.sizeX + 1) + x) * (g.sizeZ + 1) + z;
    return readI32(g.heights + static_cast<uint64_t>(index) * 4, 0);
}

/**
 * The ground's height at a point, as ActorReader.groundHeight works it out: bilinear between the
 * tile's corner heights, taken from the level above under a bridge.
 *
 * @param g     the scene
 * @param fx    the local x
 * @param fz    the local y (north)
 * @param plane the level
 * @return the height (more negative is higher), 0 outside the scene
 */
int32_t groundHeight(const Ground &g, int32_t fx, int32_t fz, int32_t plane) {
    int32_t tx = fx >> 7;
    int32_t tz = fz >> 7;
    if (tx < 0 || tz < 0 || tx > g.sizeX - 1 || tz > g.sizeZ - 1) {
        return 0;
    }
    int32_t level = plane;
    if (plane < 3 && g.settings != 0) {
        uint8_t flags = 0;
        uint64_t at = g.settings + static_cast<uint64_t>(g.sizeX + tx) * static_cast<uint64_t>(g.sizeZ) + tz;
        if (safeRead(at, &flags, 1) && (flags & 2) != 0) {
            level = plane + 1;
        }
    }
    int32_t xf = fx & 127;
    int32_t zf = fz & 127;
    int32_t sw = cornerHeight(g, level, tx, tz);
    int32_t se = cornerHeight(g, level, tx + 1, tz);
    int32_t nw = cornerHeight(g, level, tx, tz + 1);
    int32_t ne = cornerHeight(g, level, tx + 1, tz + 1);
    int32_t south = (sw * (128 - xf) + se * xf) >> 7;
    int32_t north = (nw * (128 - xf) + ne * xf) >> 7;
    return (south * (128 - zf) + north * zf) >> 7;
}

/**
 * The height a point of an item is drawn at: the ground under it, looked up just inside the scene
 * for a point past its edge, as Perspective.getCanvasTileAreaPoly does, less the item's lift.
 *
 * @param g    the scene
 * @param x    the local x
 * @param y    the local y (north)
 * @param lift how far above the ground
 * @return the height (more negative is higher)
 */
float liftedHeight(const Ground &g, int32_t x, int32_t y, int32_t lift) {
    int32_t groundX = std::clamp(x, 0, g.width * 128 - 1);
    int32_t groundY = std::clamp(y, 0, g.height * 128 - 1);
    return static_cast<float>(groundHeight(g, groundX, groundY, g.plane)) - static_cast<float>(lift);
}

/**
 * The actor an anchor names, if the top-level world still holds it: the NPC at its index created on
 * its cycle, or the player at its index and address.
 *
 * @param world the top-level World*
 * @param a     the anchor, of an actor kind
 * @param cache the last actor looked up, which is reused if the anchor names it again
 * @return the actor, or 0 if its index is empty or holds another actor
 */
uint64_t findActor(uint64_t world, const Anchor &a, ActorCache &cache) {
    bool player = a.kind == ANCHOR_PLAYER || a.kind == ANCHOR_PLAYER_TILE;
    if (cache.valid && cache.player == player && cache.id == a.id && cache.check == a.check) {
        return cache.actor;
    }
    uint64_t actor = hashGet(world + (player ? g_layout.players : g_layout.npcs), a.id);
    if (actor != 0) {
        bool same = player ? static_cast<uint32_t>(actor) == static_cast<uint32_t>(a.check)
                           : readI32(actor + g_layout.spawnCycle, ~a.check) == a.check;
        if (!same) {
            actor = 0;
        }
    }
    cache = {true, player, a.id, a.check, actor};
    return actor;
}

/**
 * An anchor's point in local units, shifted by its dx and dy: an actor's fine position, the centre of
 * the tile the server put it on, or the centre of a world tile on the plane the frame shows.
 *
 * @param world the top-level World*
 * @param g     the scene
 * @param a     the anchor
 * @param cache the last actor looked up
 * @param x     receives the local x
 * @param y     receives the local y (north)
 * @return false if the actor is gone, the tile is on another plane or the point is outside the scene
 */
bool anchorPoint(uint64_t world, const Ground &g, const Anchor &a, ActorCache &cache, int32_t &x, int32_t &y) {
    const Layout &l = g_layout;
    int64_t px = 0;
    int64_t py = 0;
    if (a.kind == ANCHOR_TILE) {
        if ((a.plane != ANCHOR_ANY_PLANE && a.plane != g.plane) || g.baseX == INT_MIN || g.baseZ == INT_MIN) {
            return false;
        }
        int64_t tx = static_cast<int64_t>(a.id) - g.baseX;
        int64_t tz = static_cast<int64_t>(a.check) - g.baseZ;
        if (tx < 0 || tz < 0 || tx >= g.width || tz >= g.height) {
            return false;
        }
        px = tx * 128 + 64;
        py = tz * 128 + 64;
    } else {
        uint64_t actor = findActor(world, a, cache);
        if (actor == 0) {
            return false;
        }
        if (a.kind == ANCHOR_NPC || a.kind == ANCHOR_PLAYER) {
            int32_t fx = readI32(actor + l.fineX, INT_MIN);
            int32_t fz = readI32(actor + l.fineZ, INT_MIN);
            if (fx == INT_MIN || fz == INT_MIN) {
                return false;
            }
            px = fx;
            py = fz;
        } else {
            int32_t tx = readI32(actor + l.pathX, -1);
            int32_t tz = readI32(actor + l.pathZ, -1);
            if (tx < 0 || tz < 0 || tx >= MAX_SCENE || tz >= MAX_SCENE) {
                return false;
            }
            px = static_cast<int64_t>(tx) * 128 + 64;
            py = static_cast<int64_t>(tz) * 128 + 64;
        }
    }
    px += a.dx;
    py += a.dy;
    if (px < 0 || py < 0 || (px >> 7) >= g.width || (py >> 7) >= g.height) {
        return false;
    }
    x = static_cast<int32_t>(px);
    y = static_cast<int32_t>(py);
    return true;
}

/**
 * Premultiplies an ARGB colour.
 *
 * @param argb the colour, alpha in the high byte
 * @return premultiplied RGBA, red in the low byte
 */
uint32_t premultiply(uint32_t argb) {
    uint32_t a = argb >> 24;
    uint32_t r = ((argb >> 16 & 0xff) * a + 127) / 255;
    uint32_t g = ((argb >> 8 & 0xff) * a + 127) / 255;
    uint32_t b = ((argb & 0xff) * a + 127) / 255;
    return r | g << 8 | b << 16 | a << 24;
}

/**
 * A line's half width in window pixels.
 *
 * @param c           the camera
 * @param strokeWidth the width in sixteenths of a canvas pixel
 * @return half the width
 */
float halfWidthOf(const Camera &c, uint16_t strokeWidth) {
    return strokeWidth / 16.0f * c.windowPerCanvas / 2.0f;
}

/**
 * Adds an untextured vertex.
 *
 * @param out       the vertices
 * @param p         where
 * @param colour    premultiplied RGBA
 * @param distance  the signed distance across a stroke
 * @param halfWidth the stroke's half width, FILL_HALF_WIDTH for a fill
 */
void pushPlain(std::vector<Vertex> &out, ScreenPoint p, uint32_t colour, float distance, float halfWidth) {
    out.push_back(Vertex{p.x, p.y, 0.0f, 0.0f, WHITE_UV, WHITE_UV, colour, distance, halfWidth});
}

/**
 * The unit vector from one point to another, or +x if they coincide.
 *
 * @param from the start
 * @param to   the end
 * @return the direction
 */
ScreenPoint direction(ScreenPoint from, ScreenPoint to) {
    float dx = to.x - from.x;
    float dy = to.y - from.y;
    float length = std::sqrt(dx * dx + dy * dy);
    if (length < 1.0e-6f) {
        return {1.0f, 0.0f};
    }
    return {dx / length, dy / length};
}

/**
 * Adds a line through points as triangles: a miter-joined band reaching one pixel past the line's
 * half width on both sides, which the fragment shader fades out for anti-aliasing. A closed line joins
 * its last point to its first; an open one ends square.
 *
 * @param out       the vertices
 * @param points    the points
 * @param n         how many
 * @param closed    whether the last point joins the first
 * @param halfWidth the line's half width in window pixels
 * @param colour    premultiplied RGBA
 */
void strokePath(std::vector<Vertex> &out, const ScreenPoint *points, size_t n, bool closed, float halfWidth,
                uint32_t colour) {
    if (n < 2) {
        return;
    }
    if (n == 2) {
        closed = false;
    }
    g_inner.resize(n);
    g_outer.resize(n);
    float reach = halfWidth + 1.0f;
    for (size_t i = 0; i < n; i++) {
        ScreenPoint p = points[i];
        bool hasIn = closed || i > 0;
        bool hasOut = closed || i + 1 < n;
        ScreenPoint in = hasIn ? direction(points[(i + n - 1) % n], p) : ScreenPoint{0.0f, 0.0f};
        ScreenPoint on = hasOut ? direction(p, points[(i + 1) % n]) : in;
        if (!hasIn) {
            in = on;
        }
        ScreenPoint n0{-in.y, in.x};
        ScreenPoint n1{-on.y, on.x};
        ScreenPoint miter{n0.x + n1.x, n0.y + n1.y};
        float length = std::sqrt(miter.x * miter.x + miter.y * miter.y);
        if (length < 1.0e-4f) {
            miter = n1;
        } else {
            miter = {miter.x / length, miter.y / length};
        }
        float cosine = std::max(miter.x * n1.x + miter.y * n1.y, 1.0f / MITER_LIMIT);
        float extent = reach / cosine;
        g_outer[i] = {p.x + miter.x * extent, p.y + miter.y * extent};
        g_inner[i] = {p.x - miter.x * extent, p.y - miter.y * extent};
    }
    size_t segments = closed ? n : n - 1;
    for (size_t i = 0; i < segments; i++) {
        size_t j = (i + 1) % n;
        pushPlain(out, g_inner[i], colour, -reach, halfWidth);
        pushPlain(out, g_outer[i], colour, reach, halfWidth);
        pushPlain(out, g_outer[j], colour, reach, halfWidth);
        pushPlain(out, g_inner[i], colour, -reach, halfWidth);
        pushPlain(out, g_outer[j], colour, reach, halfWidth);
        pushPlain(out, g_inner[j], colour, -reach, halfWidth);
    }
}

/**
 * Adds a convex polygon's fill as a fan of triangles.
 *
 * @param out    the vertices
 * @param points the polygon's corners
 * @param n      how many
 * @param colour premultiplied RGBA
 */
void fillPolygon(std::vector<Vertex> &out, const ScreenPoint *points, size_t n, uint32_t colour) {
    for (size_t i = 1; i + 1 < n; i++) {
        pushPlain(out, points[0], colour, 0.0f, FILL_HALF_WIDTH);
        pushPlain(out, points[i], colour, 0.0f, FILL_HALF_WIDTH);
        pushPlain(out, points[i + 1], colour, 0.0f, FILL_HALF_WIDTH);
    }
}

/**
 * Adds a line through points the camera sees, cutting it where it passes behind the camera: each
 * stretch in front is stroked on its own.
 *
 * @param out       the vertices
 * @param c         the camera
 * @param view      the points as the camera sees them
 * @param n         how many
 * @param halfWidth the line's half width in window pixels
 * @param colour    premultiplied RGBA
 */
void strokeClipped(std::vector<Vertex> &out, const Camera &c, const ViewPoint *view, size_t n, float halfWidth,
                   uint32_t colour) {
    g_points.clear();
    auto flush = [&] {
        strokePath(out, g_points.data(), g_points.size(), false, halfWidth, colour);
        g_points.clear();
    };
    auto add = [&](const ViewPoint &v) {
        ScreenPoint p{};
        if (toScreen(c, v, p)) {
            g_points.push_back(p);
        }
    };
    auto cut = [](const ViewPoint &front, const ViewPoint &behind) {
        float t = (front.depth - NEAR_DEPTH) / (front.depth - behind.depth);
        return ViewPoint{front.right + (behind.right - front.right) * t, front.down + (behind.down - front.down) * t,
                         NEAR_DEPTH};
    };
    for (size_t i = 0; i < n; i++) {
        bool visible = view[i].depth >= NEAR_DEPTH;
        if (i > 0) {
            bool before = view[i - 1].depth >= NEAR_DEPTH;
            if (before && !visible) {
                add(cut(view[i - 1], view[i]));
                flush();
            } else if (!before && visible) {
                add(cut(view[i], view[i - 1]));
            }
        }
        if (visible) {
            add(view[i]);
        }
    }
    flush();
}

/**
 * Adds a tile area: its outline, then its fill over it, as OverlayUtil.renderPolygon draws them. The
 * corners follow the ground, each looked up just inside the scene.
 *
 * @param out  the vertices
 * @param c    the camera
 * @param g    the scene
 * @param item the item
 * @param x    the area's centre, local x
 * @param y    the area's centre, local y
 */
void tileArea(std::vector<Vertex> &out, const Camera &c, const Ground &g, const Item &item, int32_t x, int32_t y) {
    int32_t halfX = item.sizeX * 128 / 2;
    int32_t halfY = item.sizeY * 128 / 2;
    int32_t corners[4][2] = {{x - halfX, y - halfY}, {x + halfX, y - halfY}, {x + halfX, y + halfY},
                             {x - halfX, y + halfY}};
    ScreenPoint points[4];
    for (int i = 0; i < 4; i++) {
        float height = liftedHeight(g, corners[i][0], corners[i][1], item.anchor.lift);
        if (!project(c, static_cast<float>(corners[i][0]), static_cast<float>(corners[i][1]), height, points[i])) {
            return;
        }
    }
    uint32_t stroke = premultiply(item.stroke);
    float halfWidth = halfWidthOf(c, item.strokeWidth);
    if (stroke != 0 && halfWidth > 0) {
        strokePath(out, points, 4, true, halfWidth, stroke);
    }
    uint32_t fill = premultiply(item.fill);
    if (fill != 0) {
        fillPolygon(out, points, 4, fill);
    }
}

/**
 * Adds a path: a line through points on the ground around its anchor. A closed path is outlined and
 * then filled, unless a point is behind the camera, which leaves it out; an open path is cut there.
 *
 * @param out  the vertices
 * @param c    the camera
 * @param g    the scene
 * @param item the item
 * @param list the list holding its points
 * @param x    the anchor's local x
 * @param y    the anchor's local y
 */
void path(std::vector<Vertex> &out, const Camera &c, const Ground &g, const Item &item, const List &list, int32_t x,
          int32_t y) {
    g_view.clear();
    for (uint32_t i = 0; i < item.count; i++) {
        const PathPoint &p = list.points[item.first + i];
        int64_t px = std::clamp(static_cast<int64_t>(x) + p.dx, -MAX_LOCAL, MAX_LOCAL);
        int64_t py = std::clamp(static_cast<int64_t>(y) + p.dy, -MAX_LOCAL, MAX_LOCAL);
        float height = liftedHeight(g, static_cast<int32_t>(px), static_cast<int32_t>(py), item.anchor.lift);
        g_view.push_back(toView(c, static_cast<float>(px), static_cast<float>(py), height));
    }
    uint32_t stroke = premultiply(item.stroke);
    float halfWidth = halfWidthOf(c, item.strokeWidth);
    bool lined = stroke != 0 && halfWidth > 0;
    if (!item.closed) {
        if (lined) {
            strokeClipped(out, c, g_view.data(), g_view.size(), halfWidth, stroke);
        }
        return;
    }
    g_points.resize(g_view.size());
    for (size_t i = 0; i < g_view.size(); i++) {
        if (!toScreen(c, g_view[i], g_points[i])) {
            return;
        }
    }
    // strokePath fills g_inner and g_outer, not g_points, so the points stay put for the fill
    if (lined) {
        strokePath(out, g_points.data(), g_points.size(), true, halfWidth, stroke);
    }
    uint32_t fill = premultiply(item.fill);
    if (fill != 0) {
        fillPolygon(out, g_points.data(), g_points.size(), fill);
    }
}

/**
 * Adds a straight line between two points, each lifted above the ground under it, cut where it passes
 * behind the camera.
 *
 * @param out  the vertices
 * @param c    the camera
 * @param g    the scene
 * @param item the item
 * @param x    one end's local x
 * @param y    its local y
 * @param toX  the other end's local x
 * @param toY  its local y
 */
void line(std::vector<Vertex> &out, const Camera &c, const Ground &g, const Item &item, int32_t x, int32_t y,
          int32_t toX, int32_t toY) {
    uint32_t colour = premultiply(item.stroke);
    float halfWidth = halfWidthOf(c, item.strokeWidth);
    if (colour == 0 || !(halfWidth > 0)) {
        return;
    }
    ViewPoint ends[2] = {
            toView(c, static_cast<float>(x), static_cast<float>(y), liftedHeight(g, x, y, item.anchor.lift)),
            toView(c, static_cast<float>(toX), static_cast<float>(toY), liftedHeight(g, toX, toY, item.to.lift))};
    strokeClipped(out, c, ends, 2, halfWidth, colour);
}

/**
 * Adds an image from the atlas: two triangles whose corners sit on a projected point and carry their
 * offset from it, so the present can place them on whole framebuffer pixels.
 *
 * @param out     the vertices
 * @param at      the projected point, in window pixels
 * @param atlasX  the image's left edge in the atlas
 * @param atlasY  its top edge
 * @param width   its width
 * @param height  its height
 * @param offsetX its left edge relative to the point, in framebuffer pixels
 * @param offsetY its top edge relative to the point
 * @param colour  premultiplied RGBA the image is multiplied by
 */
void image(std::vector<Vertex> &out, ScreenPoint at, uint16_t atlasX, uint16_t atlasY, uint16_t width,
           uint16_t height, float offsetX, float offsetY, uint32_t colour) {
    constexpr float SIZE = static_cast<float>(DRAW_ATLAS_SIZE);
    float u0 = atlasX / SIZE;
    float v0 = atlasY / SIZE;
    float u1 = (atlasX + width) / SIZE;
    float v1 = (atlasY + height) / SIZE;
    float x1 = offsetX + width;
    float y1 = offsetY + height;
    Vertex corners[4] = {{at.x, at.y, offsetX, offsetY, u0, v0, colour, 0.0f, -1.0f},
                         {at.x, at.y, x1, offsetY, u1, v0, colour, 0.0f, -1.0f},
                         {at.x, at.y, x1, y1, u1, v1, colour, 0.0f, -1.0f},
                         {at.x, at.y, offsetX, y1, u0, v1, colour, 0.0f, -1.0f}};
    for (int i : {0, 1, 2, 0, 2, 3}) {
        out.push_back(corners[i]);
    }
}

/**
 * Adds a text's glyphs, shifted and tinted.
 *
 * @param out    the vertices
 * @param at     the text's projected anchor
 * @param item   the item
 * @param list   the list holding its glyphs
 * @param dx     the shift right, in framebuffer pixels
 * @param dy     the shift down
 * @param colour premultiplied RGBA
 */
void glyphs(std::vector<Vertex> &out, ScreenPoint at, const Item &item, const List &list, float dx, float dy,
            uint32_t colour) {
    for (uint32_t i = 0; i < item.count; i++) {
        const Glyph &glyph = list.glyphs[item.first + i];
        image(out, at, glyph.atlasX, glyph.atlasY, glyph.width, glyph.height, glyph.x + dx, glyph.y + dy, colour);
    }
}

/**
 * Adds a text at its anchor's place on the screen: its effect in black, as opaque as the text, then
 * the text over it.
 *
 * @param out  the vertices
 * @param c    the camera
 * @param g    the scene
 * @param item the item
 * @param list the list holding its glyphs
 * @param x    the anchor's local x
 * @param y    the anchor's local y
 */
void text(std::vector<Vertex> &out, const Camera &c, const Ground &g, const Item &item, const List &list, int32_t x,
          int32_t y) {
    ScreenPoint at{};
    if (!project(c, static_cast<float>(x), static_cast<float>(y), liftedHeight(g, x, y, item.anchor.lift), at)) {
        return;
    }
    uint32_t black = premultiply(item.stroke & 0xff000000u);
    float reach = item.effectOffset;
    if (item.effect == TEXT_EFFECT_SHADOW) {
        glyphs(out, at, item, list, reach, reach, black);
    } else if (item.effect == TEXT_EFFECT_OUTLINE) {
        glyphs(out, at, item, list, 0.0f, reach, black);
        glyphs(out, at, item, list, 0.0f, -reach, black);
        glyphs(out, at, item, list, reach, 0.0f, black);
        glyphs(out, at, item, list, -reach, 0.0f, black);
    }
    glyphs(out, at, item, list, 0.0f, 0.0f, premultiply(item.stroke));
}

/**
 * Adds a sprite at its anchor's place on the screen.
 *
 * @param out  the vertices
 * @param c    the camera
 * @param g    the scene
 * @param item the item
 * @param x    the anchor's local x
 * @param y    the anchor's local y
 */
void sprite(std::vector<Vertex> &out, const Camera &c, const Ground &g, const Item &item, int32_t x, int32_t y) {
    ScreenPoint at{};
    if (!project(c, static_cast<float>(x), static_cast<float>(y), liftedHeight(g, x, y, item.anchor.lift), at)) {
        return;
    }
    image(out, at, item.atlasX, item.atlasY, item.atlasW, item.atlasH, item.offsetX, item.offsetY, OPAQUE_WHITE);
}

/**
 * Whether an item is drawn from the atlas, and so goes over the shapes and waits for the atlas.
 *
 * @param kind the item's kind
 * @return true for a sprite or a text
 */
bool usesAtlas(uint8_t kind) {
    return kind == DRAW_SPRITE || kind == DRAW_TEXT;
}

/**
 * Resolves every item against the frame's state into a batch: the shapes first, then the sprites and
 * texts over them. An item whose actor is gone, whose tile is on another plane, or whose point is
 * outside the scene or behind the camera, adds nothing.
 *
 * @param b the batch, empty
 */
void build(Batch &b) {
    uint64_t client = calls::clientPointer();
    uint64_t world = client == 0 ? 0 : readU64(client + g_layout.topLevelWorld, 0);
    Ground g{};
    Camera c{};
    if (world == 0 || !readGround(world, g)) {
        return;
    }
    if (!readCamera(client, g.scene, c)) {
        return;
    }
    b.screenWidth = c.screenWidth;
    b.screenHeight = c.screenHeight;
    const List &list = g_list;
    for (bool atlas : {false, true}) {
        if (atlas) {
            b.spriteStart = b.vertices.size();
        }
        ActorCache cache;
        for (const Item &item : list.items) {
            if (usesAtlas(item.kind) != atlas) {
                continue;
            }
            int32_t x = 0;
            int32_t y = 0;
            if (!anchorPoint(world, g, item.anchor, cache, x, y)) {
                continue;
            }
            switch (item.kind) {
                case DRAW_TILE_AREA:
                    tileArea(b.vertices, c, g, item, x, y);
                    break;
                case DRAW_PATH:
                    path(b.vertices, c, g, item, list, x, y);
                    break;
                case DRAW_LINE: {
                    int32_t toX = 0;
                    int32_t toY = 0;
                    if (anchorPoint(world, g, item.to, cache, toX, toY)) {
                        line(b.vertices, c, g, item, x, y, toX, toY);
                    }
                    break;
                }
                case DRAW_SPRITE:
                    sprite(b.vertices, c, g, item, x, y);
                    break;
                case DRAW_TEXT:
                    text(b.vertices, c, g, item, list, x, y);
                    break;
                default:
                    break;
            }
        }
    }
}

/**
 * Puts a built batch in the oldest slot, giving the batch that slot's storage to build into next.
 *
 * @param b the batch; holds the old slot's contents after
 */
void publish(Batch &b) {
    AcquireSRWLockExclusive(&g_slotLock);
    int oldest = 0;
    for (int i = 1; i < SLOTS; i++) {
        if (g_slots[i].seq < g_slots[oldest].seq) {
            oldest = i;
        }
    }
    if (++g_seq == 0) {
        ++g_seq; // 0 marks an empty slot
    }
    b.seq = g_seq;
    std::swap(g_slots[oldest], b);
    ReleaseSRWLockExclusive(&g_slotLock);
}

/**
 * Reads an anchor of a DRAW_LIST command.
 *
 * @param r the command's reader
 * @param a receives the anchor
 * @return false if it is malformed
 */
bool readAnchor(FrameReader &r, Anchor &a) {
    return r.get(a.kind) && r.get(a.plane) && r.get(a.id) && r.get(a.check) && r.get(a.dx) && r.get(a.dy)
           && r.get(a.lift) && a.kind <= ANCHOR_TILE;
}

/**
 * Whether an image lies inside the atlas.
 *
 * @param x      its left edge
 * @param y      its top edge
 * @param width  its width
 * @param height its height
 * @return true if it has a size and fits
 */
bool inAtlas(uint16_t x, uint16_t y, uint16_t width, uint16_t height) {
    return width > 0 && height > 0 && static_cast<uint32_t>(x) + width <= DRAW_ATLAS_SIZE
           && static_cast<uint32_t>(y) + height <= DRAW_ATLAS_SIZE;
}

/**
 * Reads one item of a DRAW_LIST command, adding a path's points and a text's glyphs to the list.
 *
 * @param r    the command's reader
 * @param list the list being read, which receives the points and glyphs
 * @param item receives the item
 * @return false if it is malformed
 */
bool readItem(FrameReader &r, List &list, Item &item) {
    if (!r.get(item.kind) || !readAnchor(r, item.anchor)) {
        return false;
    }
    switch (item.kind) {
        case DRAW_TILE_AREA:
            return r.get(item.sizeX) && r.get(item.sizeY) && r.get(item.stroke) && r.get(item.fill)
                   && r.get(item.strokeWidth) && item.sizeX > 0 && item.sizeY > 0 && item.sizeX <= MAX_TILE_SPAN
                   && item.sizeY <= MAX_TILE_SPAN;
        case DRAW_SPRITE:
            return r.get(item.atlasX) && r.get(item.atlasY) && r.get(item.atlasW) && r.get(item.atlasH)
                   && r.get(item.offsetX) && r.get(item.offsetY)
                   && inAtlas(item.atlasX, item.atlasY, item.atlasW, item.atlasH);
        case DRAW_PATH: {
            uint16_t count = 0;
            if (!r.get(item.closed) || !r.get(item.stroke) || !r.get(item.fill) || !r.get(item.strokeWidth)
                    || !r.get(count) || count < 2 || count > MAX_PATH_POINTS
                    || list.points.size() + list.glyphs.size() + count > MAX_DRAW_POINTS) {
                return false;
            }
            item.first = static_cast<uint32_t>(list.points.size());
            item.count = count;
            for (uint16_t i = 0; i < count; i++) {
                PathPoint p{};
                if (!r.get(p.dx) || !r.get(p.dy)) {
                    return false;
                }
                list.points.push_back(p);
            }
            return true;
        }
        case DRAW_LINE:
            return readAnchor(r, item.to) && r.get(item.stroke) && r.get(item.strokeWidth);
        case DRAW_TEXT: {
            uint16_t count = 0;
            if (!r.get(item.stroke) || !r.get(item.effect) || !r.get(item.effectOffset) || !r.get(count)
                    || item.effect > TEXT_EFFECT_OUTLINE || count == 0 || count > MAX_TEXT_GLYPHS
                    || list.points.size() + list.glyphs.size() + count > MAX_DRAW_POINTS) {
                return false;
            }
            item.first = static_cast<uint32_t>(list.glyphs.size());
            item.count = count;
            for (uint16_t i = 0; i < count; i++) {
                Glyph glyph{};
                if (!r.get(glyph.atlasX) || !r.get(glyph.atlasY) || !r.get(glyph.width) || !r.get(glyph.height)
                        || !r.get(glyph.x) || !r.get(glyph.y)
                        || !inAtlas(glyph.atlasX, glyph.atlasY, glyph.width, glyph.height)) {
                    return false;
                }
                list.glyphs.push_back(glyph);
            }
            return true;
        }
        default:
            return false;
    }
}

} // namespace

void install(FrameReader r) {
    if (g_ready.load(std::memory_order_acquire)) {
        return;
    }
    Layout l{};
    uint32_t *fields[] = {&l.topLevelWorld, &l.scene, &l.plane, &l.width, &l.height, &l.npcs, &l.mapBuckets,
                          &l.mapBucketCount, &l.nodeKey, &l.nodeValue, &l.nodeNext, &l.spawnCycle, &l.fineX,
                          &l.fineZ, &l.pathX, &l.pathZ, &l.sizeX, &l.sizeZ, &l.tileSettings, &l.heights,
                          &l.cameraTrig, &l.cameraPos, &l.scale, &l.renderer, &l.viewport, &l.centerX,
                          &l.centerY, &l.offsetX, &l.offsetY, &l.canvasWidth, &l.canvasHeight, &l.screenWidth,
                          &l.screenHeight, &l.players, &l.baseX, &l.baseZ};
    for (uint32_t *field : fields) {
        if (!r.get(*field) || *field == NONE) {
            return;
        }
    }
    g_layout = l;
    g_ready.store(true, std::memory_order_release);
}

bool live() {
    return g_ready.load(std::memory_order_acquire) && frames::live();
}

void sprites(FrameReader r) {
    if (!live()) {
        return;
    }
    uint16_t count = 0;
    if (!r.get(count)) {
        return;
    }
    AcquireSRWLockExclusive(&g_atlasLock);
    ensureAtlas();
    for (uint16_t i = 0; i < count; i++) {
        uint16_t x16 = 0;
        uint16_t y16 = 0;
        uint16_t w16 = 0;
        uint16_t h16 = 0;
        if (!r.get(x16) || !r.get(y16) || !r.get(w16) || !r.get(h16)) {
            break;
        }
        uint32_t x = x16;
        uint32_t y = y16;
        uint32_t w = w16;
        uint32_t h = h16;
        if (w == 0 || h == 0 || x + w > DRAW_ATLAS_SIZE || y + h > DRAW_ATLAS_SIZE
                || (x < DRAW_ATLAS_WHITE && y < DRAW_ATLAS_WHITE) || r.left < static_cast<size_t>(w) * h * 4) {
            break; // a malformed sprite: keep the ones before it
        }
        for (uint32_t row = 0; row < h; row++) {
            r.bytes(g_atlas.data() + (y + row) * ATLAS_ROW + static_cast<size_t>(x) * 4, static_cast<size_t>(w) * 4);
        }
        g_dirtyTop = std::min(g_dirtyTop, y);
        g_dirtyBottom = std::max(g_dirtyBottom, y + h);
    }
    g_atlasVersion++;
    ReleaseSRWLockExclusive(&g_atlasLock);
}

void command(FrameReader r) {
    if (!live()) {
        return;
    }
    List list;
    uint16_t count = 0;
    if (!r.get(count) || count > MAX_DRAW_ITEMS) {
        return;
    }
    list.items.resize(count);
    for (Item &item : list.items) {
        if (!readItem(r, list, item)) {
            return; // a malformed command changes nothing
        }
    }
    AcquireSRWLockShared(&g_atlasLock);
    list.atlasVersion = g_atlasVersion; // every sprite sent before this list is in the atlas by now
    ReleaseSRWLockShared(&g_atlasLock);
    AcquireSRWLockExclusive(&g_pendingLock);
    g_pending = std::move(list);
    g_hasPending.store(true, std::memory_order_release);
    ReleaseSRWLockExclusive(&g_pendingLock);
}

void resolve(uint64_t frame) {
    if (!g_ready.load(std::memory_order_acquire)) {
        return;
    }
    takePending();
    Batch &b = g_build;
    b.vertices.clear();
    b.frame = frame;
    b.screenWidth = 0;
    b.screenHeight = 0;
    b.atlasVersion = g_list.atlasVersion;
    b.spriteStart = 0;
    if (!g_list.items.empty()) {
        build(b);
    }
    publish(b);
}

void clear() {
    AcquireSRWLockExclusive(&g_pendingLock);
    g_pending = List{};
    g_hasPending.store(true, std::memory_order_release);
    ReleaseSRWLockExclusive(&g_pendingLock);
}

bool takeBatch(uint64_t frame, Batch &out) {
    AcquireSRWLockExclusive(&g_slotLock);
    int match = -1;
    int newest = -1;
    for (int i = 0; i < SLOTS; i++) {
        const Batch &slot = g_slots[i];
        if (slot.seq == 0) {
            continue;
        }
        if (newest < 0 || slot.seq > g_slots[newest].seq) {
            newest = i;
        }
        if (slot.frame == frame && (match < 0 || slot.seq > g_slots[match].seq)) {
            match = i;
        }
    }
    int pick = match >= 0 ? match : newest;
    if (pick < 0) {
        ReleaseSRWLockExclusive(&g_slotLock);
        return false;
    }
    std::swap(out, g_slots[pick]);
    g_slots[pick].seq = 0;
    for (Batch &slot : g_slots) {
        if (slot.seq != 0 && slot.seq < out.seq) {
            slot.seq = 0; // queued before the frame being presented: never presented now
        }
    }
    ReleaseSRWLockExclusive(&g_slotLock);
    return true;
}

bool copyAtlas(bool all, std::vector<uint8_t> &pixels, uint32_t &top, uint32_t &bottom, uint32_t &version) {
    if (!TryAcquireSRWLockExclusive(&g_atlasLock)) {
        return false;
    }
    ensureAtlas();
    top = all ? 0 : g_dirtyTop;
    bottom = all ? DRAW_ATLAS_SIZE : g_dirtyBottom;
    if (bottom > top) {
        pixels.assign(g_atlas.begin() + static_cast<ptrdiff_t>(top * ATLAS_ROW),
                      g_atlas.begin() + static_cast<ptrdiff_t>(bottom * ATLAS_ROW));
    } else {
        bottom = top;
    }
    version = g_atlasVersion;
    g_dirtyTop = DRAW_ATLAS_SIZE;
    g_dirtyBottom = 0;
    ReleaseSRWLockExclusive(&g_atlasLock);
    return true;
}

} // namespace kraken::drawlist
