# In-Game Drawing

Three features run inside the game's process through the native hook. Highlights make the game outline models and
tiles in its own 3D scene: the DLL calls the client's highlight functions on the game thread. Overlays are Kraken's
Java2D frames, which the DLL composites into the game's OpenGL frame just before it is shown. The anchored draw list
is shapes, sprites and text tied to NPCs, players and world tiles, which the DLL places and draws in every frame from
that frame's own state.

They divide the work by what is drawn. Anything that belongs to a place in the game world (a marked tile, a label
over an NPC, a dev tool's outlines) goes to the game's highlights or the draw list, through a
[world layer](#world-layers), so it stays on what it marks while the camera moves. Anything that belongs to the
screen (an info panel, a counter) is an overlay. The overlay path can still draw world things, but it places them from
a read of the game made after the frame was built, so they trail a moving camera.

All three use the hook's loopback connection, described in [native-hook.md](native-hook.md) and [native-protocol.md](native-protocol.md). User-level
behaviour is in [the client guide](../client.md#overlays), [the API guide](../api.md#highlights) and
[writing plugins](../writing-plugins.md#overlays).

```mermaid
flowchart LR
    subgraph Kraken["Kraken (Java)"]
        plugin["Plugin"] --> hl["Highlights and HighlightChannel"]
        hl --> srv["NativeEventServer"]
        renderer["OverlayRenderer"] --> surface["GameSurface"]
        surface --> srv
    end
    subgraph DLL["kraken_hook.dll"]
        reader["reader thread"] --> queue["call queue"]
        queue --> pump["pump detour<br/>appUpdate on the game thread"]
        present["present detour<br/>SwapBuffers"]
        endframe["endFrame detour<br/>frame sync on the game thread"]
        writer["writer thread<br/>STATUS, FRAME, FPS, DRAW"]
    end
    srv -->|"CALLS, SURFACE, FRAME_LIMIT, FRAME_SYNC, FRAME_DONE"| reader
    pump -->|"calls into the client"| game["client highlight functions"]
    pump -->|"CALLS_DONE"| srv
    surface -.->|"shared memory KOV1"| present
    writer -->|"FRAME, FPS, DRAW"| srv
    endframe -->|"a tag to draw"| writer
    reader -->|"FRAME_DONE"| endframe
    endframe -.->|"the frame's tag"| present
```

## Key Files

| Path | Role |
|---|---|
| [`Highlights.java`](../../api/src/main/java/com/kraken/api/highlight/Highlights.java) | Channel allocation, remembered state, reconnect re-apply, call building |
| [`HighlightChannel.java`](../../api/src/main/java/com/kraken/api/highlight/HighlightChannel.java) | A held channel: `configure`, `set`, `add`, `remove`, `clear`, `release` |
| [`HighlightTarget.java`](../../api/src/main/java/com/kraken/api/highlight/HighlightTarget.java) | The target records, one per kind, and which category each belongs to |
| [`HighlightConfig.java`](../../api/src/main/java/com/kraken/api/highlight/HighlightConfig.java) | The style record, encoded into the native struct |
| [`HighlightCategory.java`](../../api/src/main/java/com/kraken/api/highlight/HighlightCategory.java) | The eight categories and the mapping keys of their functions |
| [`NativeCall.java`](../../api/src/main/java/com/kraken/api/internal/invoke/NativeCall.java) | One call: RVA, argument kinds, data block |
| [`NativeInvoker.java`](../../api/src/main/java/com/kraken/api/internal/invoke/NativeInvoker.java) | The send interface the hook provides |
| [`GameSession.java`](../../api/src/main/java/com/kraken/api/GameSession.java) | `setNativeInvoker` hands the connection to highlights and menu actions |
| [`NativeEventServer.java`](../../client/src/main/java/com/kraken/client/callback/NativeEventServer.java) | Socket, handshake, status handling, `CALLS`, `SURFACE`, `FRAME_LIMIT` |
| [`NativeProtocol.java`](../../client/src/main/java/com/kraken/client/callback/NativeProtocol.java) | Byte framing of the commands and the status messages |
| [`OverlayRenderer.java`](../../client/src/main/java/com/kraken/client/ui/overlay/OverlayRenderer.java) | When frames are due (per game frame, up to the frame rate), drawing into the game |
| [`OverlayCompositor.java`](../../client/src/main/java/com/kraken/client/ui/overlay/OverlayCompositor.java) | Layout of one frame in canvas pixels |
| [`GameSurface.java`](../../client/src/main/java/com/kraken/client/ui/overlay/GameSurface.java) | The shared-memory surface and its handshake |
| [`OverlayManager.java`](../../client/src/main/java/com/kraken/client/ui/overlay/OverlayManager.java) | Overlay order and saved placements |
| [`OverlayEditor.java`](../../client/src/main/java/com/kraken/client/ui/overlay/OverlayEditor.java) | Alt-drag move, resize and reset |
| [`FpsOverlay.java`](../../client/src/main/java/com/kraken/client/ui/overlay/FpsOverlay.java) | The Game and Overlays frame rate rows |
| [`FrameRates.java`](../../client/src/main/java/com/kraken/client/FrameRates.java) | The game's and the overlays' rates, and the unfocused cap |
| [`DevToolManager.java`](../../client/src/main/java/com/kraken/client/ui/devtools/DevToolManager.java) | Adds the `DevTools` overlay that paints the screen marks of the dev tools |
| [`DrawList.java`](../../api/src/main/java/com/kraken/api/draw/DrawList.java) | The draw list: layers, atlas placement, sending on change and on reconnect |
| [`Anchor.java`](../../api/src/main/java/com/kraken/api/draw/Anchor.java), [`DrawItem.java`](../../api/src/main/java/com/kraken/api/draw/DrawItem.java) | What an item is tied to (an NPC, a player, a world tile) and the items: tile area, path, line, sprite, text |
| [`DrawFont.java`](../../api/src/main/java/com/kraken/api/draw/DrawFont.java) | A text's font: one white image per character, drawn once at the game's pixel scale |
| [`WorldOverlays.java`](../../client/src/main/java/com/kraken/client/ui/overlay/WorldOverlays.java) | The session service plugins take world layers from |
| [`WorldLayer.java`](../../client/src/main/java/com/kraken/client/ui/overlay/WorldLayer.java) | One plugin's drawing on the scene: tiles to the game's highlights, items to the draw list |
| [`TileHighlighter.java`](../../client/src/main/java/com/kraken/client/ui/overlay/TileHighlighter.java) | Tile marks as the game's tile highlight channels, one per style |
| [`Marks.java`](../../client/src/main/java/com/kraken/client/ui/devtools/tools/Marks.java) | The dev tools' marks on the scene, as draw list items |
| [`drawlist.cpp`](../../client/src/main/native/kraken_hook/src/drawlist.cpp) | The items and the atlas the commands send, resolving them at endFrame into a batch per frame |
| [`batch.cpp`](../../client/src/main/native/kraken_hook/src/overlay/batch.cpp) | Draws a frame's batch at the present: program, vertex buffer, atlas texture |
| [`protocol.h`](../../client/src/main/native/kraken_hook/src/protocol.h) | Every constant the two sides share |
| [`calls.cpp`](../../client/src/main/native/kraken_hook/src/calls.cpp) | Queues the batches, runs them in the pump, sends CALLS_DONE |
| [`pump.cpp`](../../client/src/main/native/kraken_hook/src/pump.cpp) | The `appUpdate` detour: frame cap, then calls |
| [`connection.cpp`](../../client/src/main/native/kraken_hook/src/connection.cpp) | Reader and writer threads, STATUS, FRAME, FPS, DRAW |
| [`frames.cpp`](../../client/src/main/native/kraken_hook/src/frames.cpp) | Frame sync: the endFrame detour, frame tags, the waits for FRAME_DONE |
| [`frames.py`](../../updater/src/native_updater/frames.py) | Finds endFrame and the GL device's frame fields |
| [`overlay.cpp`](../../client/src/main/native/kraken_hook/src/overlay/overlay.cpp) | The present detour, texture upload, the draw, FRAME values |
| [`surface.cpp`](../../client/src/main/native/kraken_hook/src/overlay/surface.cpp) | Opens the named mapping and hands it to the present thread |
| [`gl.cpp`](../../client/src/main/native/kraken_hook/src/overlay/gl.cpp), [`gl_state.cpp`](../../client/src/main/native/kraken_hook/src/overlay/gl_state.cpp) | GL entry points, saving and restoring the client's GL state |
| [`guard.h`](../../client/src/main/native/kraken_hook/src/core/guard.h) | The SEH guards around every call into the client and the GL draw |
| [`highlights.py`](../../updater/src/native_updater/highlights.py) | Finds the script-op dispatcher, the channel store and the config layout |
| [`90-draw.yaml`](../../updater/src/native_updater/spec/90-draw.yaml) | Fingerprints and keys for the highlight, present, frame-step and endFrame functions and the GL device fields |
| [`241.3.json`](../../api/src/main/resources/mappings/241.3.json) | The 241.3 values the API reads |

## Highlights

### The Game's Highlight System

The client's Lua API (`osrs.ClientOp`) has `highlight*` functions. A clientscript calls one to light an NPC, a player,
an object, a ground item or a tile. The lit things are kept in a `HighlightManager` that lives inside the `Client`
object, at `Client.highlightManager`. The game draws the outline or fill itself, in the 3D scene. The draw is part of
the scene, so it has depth, it follows moving actors and the camera, and it is hidden behind walls unless the style sets
`alwaysOnTop`.

| Term | Meaning |
|---|---|
| Category | What a highlight is keyed by. The API has eight (`HighlightCategory`). The native enum also has `OPGROUP` (8), which the API doesn't expose, and `NUM_CATEGORIES` (9) |
| Channel | 0 to 31 in each category (`HighlightManager.channelMax`). A channel holds one style and the things it lights. NPC channel 0 and tile channel 0 are different channels |
| Style | A `HighlightConfig` struct: colour, outline width and the on/off flags |
| Target | The key the store uses: an NPC by index and creation cycle, a type by id, a player by display name, an object by id and tile, or a tile |

The API's javadoc says that when several channels light the same thing, the lowest channel whose style is visible draws.
This page doesn't re-check that in the native code.

### Why the DLL Calls Native Functions

Each Lua handler reads its arguments from the script stack and calls one native function with
`RCX = Client + Client.highlightManager`. The DLL calls that native function directly, with the arguments already in
registers, so no clientscript runs.

Addresses are relative virtual addresses (RVAs): offsets from the executable's load address. The mapping stores them as
RVAs, so the same entry works wherever the executable is loaded. On x64 Windows the first four integer arguments go in
RCX, RDX, R8 and R9, and the rest go on the stack. The DLL passes eight, and a function that takes fewer ignores the
extra ones.

### Finding the Functions in the Mapping

The updater starts from the clientscript op dispatcher. Ops 7000 to 7044 (`HIGHLIGHT_*`) run through one function, a
jump table indexed by `opcode - 7000`. Each category owns five consecutive ops, in `enums.highlightCategory` order:
configure, on, off, active and clear. The loc and loc type functions have no Lua binding, so the dispatcher is the only
place they can be found.

[`highlights.py`](../../updater/src/native_updater/highlights.py) does this in order:

1. `_dispatcher` finds the one function that calls both the NPC on-function and the channel store.
2. `_jump_table` reads the table and checks that every entry falls inside the dispatcher.
3. `highlight_script_ops` checks each category: configure calls the channel store with the category as argument 1; on
   and off call the same function as the Lua handler, for NPC, NPC type, object type, player and tile; and clear calls
   `highlightChannelClear` with the category as argument 1. Loc and loc type on/off come from the script ops alone.

If any check fails, the script-op keys are left out of the mapping and a note goes into the session. The config layout
comes from `highlight_config_fields`, described below. The per-function keys come from the fingerprints in
[`90-draw.yaml`](../../updater/src/native_updater/spec/90-draw.yaml): each is the function a Lua handler calls with
`arg0` equal to `client`.

The 241.3 values, which the updater re-finds per build:

| Key | 241.3 | Found by |
|---|---|---|
| `functions.highlightNpcOn` / `Off` | `0x1b9ef0` / `0x1bbdf0` | Callee of the Lua handler, `arg0` = client + manager |
| `functions.highlightNpcTypeOn` / `Off` | `0x1ba460` / `0x1bc2e0` | Same |
| `functions.highlightPlayerOn` / `Off` | `0x1ba210` / `0x1bc070` | Same |
| `functions.highlightTileOn` / `Off` | `0x1ba2e0` / `0x1bc0d0` | Same |
| `functions.highlightObjOn` / `Off` | `0x1ba0e0` / `0x1bbf60` | Same, through the obj Lua handlers |
| `functions.highlightObjTypeOn` / `Off` | `0x1bae10` / `0x1bc380` | Same |
| `functions.highlightLocOn` / `Off` | `0x1b9fb0` / `0x1bbe50` | Script ops 7011 and 7012 |
| `functions.highlightLocTypeOn` / `Off` | `0x1ba780` / `0x1bc330` | Script ops 7016 and 7017 |
| `functions.highlightChannelClear` | `0x1b9550` | The clear case, ops 7004, 7009, ... 7044 |
| `functions.highlightChannelConfigure` | `0x3ad8c0` | The Lua function itself, a sol2 wrapper: `void(void*, int, int, const HighlightConfig*)` |
| `Client.highlightManager` | `0x89680` | Field of `Client`. Its address is the first argument of every on, off and clear call |
| `globals.client` | `0xe98c18` | The `Client*` slot the DLL reads for the CLIENT arguments |
| `HighlightManager.channelMax` | `0x1f` (31) | Constant argument 2 of the channel check inside configure |
| `HighlightManager.categoryCount` | `0x9` | Constant argument 1 of the same check |
| `enums.highlightCategory` | NPC 0 to TILE 7, OPGROUP 8, NUM_CATEGORIES 9 | Enum table match |
| `HighlightManager.npcs` / `npcTypes` / `players` / `objTypes` | `0x1258` / `0x12b8` / `0x1288` / `0x1318` | Hash maps the on and off functions write |

### The HighlightConfig Layout

`highlight_config_fields` reads the layout from the sol2 registration of `osrs.ClientOp.HighlightConfig`. It finds the
registration function from the type's name, then pairs each field's name with the member offset stored just before the
call that registers it, within eight instructions. The Lua field `highlightColour` is stored as `colour`.

| Field | Offset (241.3) | Bytes | Encoded by `ConfigLayout.encode` |
|---|---|---|---|
| `colour` | `0x0` | 4 | Red, green, blue, alpha; alpha is the fill's opacity |
| `outlineWidth` | `0x4` | 2 (u16) | Little-endian short, 0 to 65535 |
| `enableModelOutline` | `0x6` | 1 | 0 or 1 |
| `enableTileOutline` | `0x7` | 1 | 0 or 1 |
| `enableModelFill` | `0x8` | 1 | 0 or 1 |
| `enableTileFill` | `0x9` | 1 | 0 or 1 |
| `alwaysOnTop` | `0xa` | 1 | 0 or 1 |
| `showInsideEdges` | `0xb` | 1 | 0 or 1 |
| `saveToFile` | `0xc` | 1 | 0 or 1 |
| `snapToGrid` | `0xd` | 1 | 0 or 1 |
| `swOnly` | `0xe` | 1 | 0 or 1 |
| `ignoreRebuild` | `0xf` | 1 | 0 or 1 |
| `disableModel` | `0x10` | 1 | 0 or 1 (documented by the client as having no effect) |

The API reserves 32 bytes (`CONFIG_BYTES = 0x20`) and sends them as one `DATA` argument. `ConfigLayout.of` returns null
if a field is missing or falls outside the reserved bytes, which keeps highlights off. The configure call is
`highlightChannelConfigure(0, category, channel, &config)`. The client packs the colour into its 16-bit HSL form, so the
colour drawn can differ slightly from the one given.

### The Java Side

**`Highlights`** is built by the `Client` constructor from the mapping. It resolves the functions, the manager offset,
the channel maximum (default 31), the category ids and the config layout. Its public methods are:

| Method | Behaviour |
|---|---|
| `channel(category)` | The highest free channel. Starts at `channelMax` and counts down, so low channels stay free for callers that want precedence. Throws `IllegalStateException` when every channel is taken |
| `channel(category, n)` | A given channel. Throws `IllegalArgumentException` out of range and `IllegalStateException` when taken |
| `isSupported(category)` | The mapping has both functions of that category. All eight are present in 241.3 |
| `setInvoker(invoker)` | Called by `GameSession.setNativeInvoker` as the connection comes up (or with null when it drops), then re-applies state |
| `releaseAll()` | Releases every channel. No code in the client calls it (see the gaps) |
| `heldChannels()` | The held channels, for diagnostics |

`send(calls)` drops null entries, which are the calls the mapping can't build. It sends nothing while no invoker is set or the mapping lacks the manager, the config layout or the configure
function. A
failed send logs `Could not send highlights to the native hook` once per connection, and `setInvoker` resets that flag.

**`HighlightChannel`** is one channel a caller holds. It is `AutoCloseable`. Methods that change state lock the
`Highlights` they came from.

| Method | Sends | Remembers |
|---|---|---|
| `configure(config)` | `highlightChannelConfigure`, only if the style changed | The style |
| `add(target)` | The on call, if the target is new | The target |
| `remove(target)` | The off call, if the target was held | |
| `set(targets)` | Off for targets no longer wanted, on for new ones. Nothing for the rest | The target set |
| `clear()` | `highlightChannelClear`, if anything was lit | Keeps the style |
| `release()`, `close()` | `highlightChannelClear`, if the channel is still registered. Frees the channel | Further use throws `IllegalStateException` |

A target of another category throws `IllegalArgumentException`. The plugins that use highlights take a channel in
`startUp`, call `set`, `add` or `remove` as things spawn and despawn, and release it in `shutDown`. The NPC Indicators
and Object Markers plugins use the NPC and LOC categories.

**Targets to calls.** Each `HighlightTarget` record maps to one pair of functions. The manager is always the first
argument, passed as `CLIENT` (`Client + 0x89680`).

| Target | Category | Functions (on / off) | Arguments after the manager |
|---|---|---|---|
| `Npc(index, creationCycle)` | `NPC` | `highlightNpcOn` / `highlightNpcOff` | index, creation cycle, channel |
| `NpcType(id)` | `NPC_TYPE` | `highlightNpcTypeOn` / `highlightNpcTypeOff` | id, channel, and a trailing false on the on call only |
| `Loc(id, tile)` | `LOC` | `highlightLocOn` / `highlightLocOff` | id, `&CoordGrid`, channel, false |
| `LocType(id)` | `LOC_TYPE` | `highlightLocTypeOn` / `highlightLocTypeOff` | id, channel, and a trailing false on the on call only |
| `Obj(id, tile)` | `OBJ` | `highlightObjOn` / `highlightObjOff` | id, `&CoordGrid`, channel, false |
| `ObjType(id)` | `OBJ_TYPE` | `highlightObjTypeOn` / `highlightObjTypeOff` | id, channel, and a trailing false on the on call only |
| `Player(name)` | `PLAYER` | `highlightPlayerOn` / `highlightPlayerOff` | `&name`, channel, and a trailing false on the on call only |
| `Tile(tile)` | `TILE` | `highlightTileOn` / `highlightTileOff` | `&CoordGrid`, channel, false |

The fifth argument of the loc and obj functions goes on the stack, which the eight-argument call covers. A
`CoordGrid` is 12 bytes, `{i32 level, i32 x, i32 z}`, in world tiles. Here `z` is north, which is the `WorldPoint` y. The
`false` is `useSourceCoord`. The client only changes tiles with x of 6400 and up (a sub-world's space). The API passes
false, which leaves the coordinates as given.

A player name is an `eastl::string` in its short form: the UTF-8 bytes inline and NUL-terminated, with the last byte
(offset 23) holding `23 - length`. That byte stays below the heap flag mask (`0x80`), so the string reads as inline. A
name longer than 23 bytes has no short form. Its target produces no call, and nothing is logged.

**Argument kinds.** Highlights use `IMM` (ids, the channel, the category, the booleans and the null `void*` of
configure), `CLIENT` (the manager) and `DATA` (coordinates, names and the config). `SCRATCH` and `INDIRECT` are used
only by [menu actions](menu-actions.md). `NativeCall.Builder.data` copies each block into the call, 8-byte aligned. The
DLL copies it again, 16-byte aligned, when it queues the batch.

### Remembered State and Reconnects

Each channel keeps its style and its targets whether or not the hook is connected. While the hook is down, changes update
that state and nothing is sent. When `setInvoker` receives a connection, it sends one batch: a clear for each channel released
while its own clear couldn't be sent, then a clear and a configure for each held channel and one on call per target, so
the game ends up in the state the channels describe.

```mermaid
sequenceDiagram
    participant Srv as NativeEventServer
    participant Sess as GameSession
    participant Hl as Highlights
    participant DLL as kraken_hook.dll
    Srv->>Sess: setNativeInvoker(null) when the socket closes
    Sess->>Hl: setInvoker(null)
    Note over Hl: channels keep their style and targets
    DLL->>Srv: connects and sends STATUS with the calls bit
    Srv->>Sess: setNativeInvoker with a new invoker
    Sess->>Hl: setInvoker(invoker)
    Hl->>Srv: one batch with clear, configure, then on for each target
    Srv->>DLL: CALLS frame
```

The reconnect batch clears a channel before it re-lights it. Highlights already in the game from before the drop are
replaced, not stacked. A channel released while the hook was down is remembered in `unsentClears` and cleared in the
same batch, so the game stops showing what it lit.

### Running a Batch

The same path runs for a plugin's change and for the reconnect batch.

```mermaid
sequenceDiagram
    participant Plugin
    participant Channel as HighlightChannel
    participant Hl as Highlights
    participant Srv as NativeEventServer
    participant Reader as DLL reader thread
    participant Pump as DLL pump on the game thread
    participant Game as Client highlight function
    Plugin->>Channel: set(targets)
    Channel->>Hl: update(channel, off, on)
    Hl->>Hl: build one NativeCall per target
    Hl->>Srv: NativeInvoker.invoke(batch)
    Srv->>Reader: CALLS frame over the socket
    Reader->>Reader: queue the batch
    Note over Pump: next appUpdate step, before logic and render
    Pump->>Game: call with RCX = Client plus manager
    Pump->>Srv: CALLS_DONE through the ring
```

1. `NativeEventServer.sendCalls` numbers the batch (`batches`, starting at 1), frames it with `NativeProtocol.calls`
   and writes it under the connection's lock. `lastSent` records the batch.
2. The DLL's reader thread parses the frame in `calls::queue`. It keeps each call's RVA, argument kinds and values, and
   a copy of its data block. A batch that arrives while the pump isn't hooked is dropped without an answer. The API
   doesn't send calls until STATUS reports the pump, so this doesn't happen in practice.
3. The pump detour (`pumpDetour`) runs `paceFrame`, then `calls::runPending`, then the original `appUpdate`. The
   pending queue is taken with a try-lock, so a busy reader thread costs one frame's delay rather than a stall.
4. Each batch gets a zeroed 4096-byte scratch block, 16-byte aligned. `runCall` resolves the arguments. `CLIENT` reads
   the `Client*` from `globals.client` and skips the call if it is null. `DATA` points into the call's block. `SCRATCH`
   points into the scratch block. `INDIRECT` reads a pointer from the client. Then `guardedCall` calls `base + rva`
   under SEH. The result is 1 when the call ran, 0 when it was skipped, and -1 when it faulted.
5. `runPending` sends one `CALLS_DONE` per batch through the ring. `NativeEventServer.status` records `lastDone`. A
   batch with failed or skipped calls logs a warning.

`CALLS_DONE` regs:

| Reg | Value |
|---|---|
| RCX | Batch id |
| RDX | Calls that ran |
| R8 | Calls that faulted or were skipped |
| R9 | Return value of the last call that ran |

Logged on failure: `Native event hook: N of the calls in batch B faulted or were skipped (R ran)`.

On exit, `ExitHandler` stops the plugins first, so their `shutDown` releases the channels and sends the clears. Then its
exit task, `flushOnExit`, waits up to one second for the last `CALLS_DONE`, before the shutdown hooks close the game.
The DLL drops calls still queued when the connection closes, so the wait lets the clears run first.

## Overlays

Plugin overlays are written into shared memory each frame, and the DLL draws them inside the game's frame. While
`GameSurface.isAvailable()` is false (the hook is reconnecting, the game has no framebuffer because it is minimized, or
GL is below 3) nothing is drawn.

### Frame Pipeline

Each frame starts on the API's poll thread (`kraken-api-poll`). `GameSession` runs its frame listener once per poll
iteration: about every 20 ms, as soon as a raise asks, and on each `GameSession.requestFrame`. The listener is
`OverlayRenderer.frame`, which the renderer registers with `ProcessAttacher`.

```mermaid
flowchart TD
    draw["DRAW: a frame ends (frame sync) or the game presents"] --> requested["drawRequested, requestFrame"]
    requested --> poll
    poll["Poll iteration: on a frame request, a raise, or about every 20 ms"] --> frame["Frame listener: OverlayRenderer.draw"]
    frame --> avail{"GameSurface.isAvailable()"}
    avail -->|"yes"| due1{"overlays added and a frame due:<br/>a new request (within the cap unless the game waits)"}
    due1 -->|"no"| stop1["return"]
    due1 -->|"yes"| clear1["clear the rows the last frame held"]
    clear1 --> compose1["scale to the framebuffer, compose into gameImage"]
    compose1 --> bands["first and last row holding a pixel"]
    bands --> publish["GameSurface.publish"]
    publish -->|"true"| counted["FrameRates.overlayFrameDrawn"]
    publish -->|"false"| clearall["clear the whole image next frame"]
    avail -->|"no"| stop2["return, nothing drawn"]
    publish --> finish["GameSurface.finish: FRAME_DONE if the game waits"]
    stop1 --> finish
```

`drawInGame` works at the framebuffer's size. It reads the framebuffer size from `GameSurface`, which the DLL reports in FRAME, and the canvas size
from the client. The image is `TYPE_INT_ARGB_PRE`, so its pixels are premultiplied. The compositor draws in canvas
pixels, so the graphics are scaled by framebuffer over canvas. Only the rows that held pixels in the last frame are
cleared. Only the rows that hold pixels now, or that the target slot held before, are copied to the surface.

**When a frame is due.** The overlay follows the game's frames: the DLL sends `DRAW` when it
wants one. The server hands each request to `GameSurface.drawRequested`, whose listener,
`OverlayRenderer.drawRequested`, calls `GameSession.requestFrame` when any overlay is added, or whenever the game waits
for the frame. That wakes the
poll loop at once, without an event read. `gameFrameDue` then draws one frame for each new request. Polls with no new
request draw nothing, since the DLL only shows the frame drawn for a game frame, or the newest. Before the first
request of a connection (while the DLL hasn't drawn the surface yet), frames are drawn on the schedule alone. After
each frame, drawn or not, `GameSurface.finish` sends `FRAME_DONE` for a request the game waits on.

There are two kinds of request:

- **Frame sync** (the default, see [Frame Sync](#frame-sync)). `DRAW` comes at the end of each game frame, tagged, and
  the game waits until the overlay for it is in the surface. It is drawn whatever the frame rate setting says.
- **Presents.** With frame sync off, `DRAW` carries the present count as the game
  presents, and nothing waits. The overlay is drawn from whatever state the game is in by then and shown at the next
  present, so it trails the scene by a frame or so, and the trail changes from frame to frame.

`FrameSchedule.due` caps the frames nothing waits on. One interval is one second divided by `overlayFrameRate` (240 by
default, 1 to 240 in the settings), held to `OverlayRenderer.MAX_FRAME_RATE` (240). A due frame moves the schedule on by one interval, so 30 fps
on a 20 ms poll averages 30. Below the game's frame rate, the cap skips game frames and the overlay lags the scene in
steps. With no overlays nothing is read or drawn, except one empty frame that clears the last one.

### Frame Sync

The client renders on two threads. The game thread runs each frame's logic and records the frame's drawing into a
frame object held by the GL device. Then `functions.renderEndFrame` queues the frame for a render thread (a
`std::thread`), which runs the commands and presents the frame. The queue holds two frame objects, so the render
thread is at most one frame behind. By the time a frame is presented, the game thread is already updating the next
one. An overlay drawn from memory read at the present can mix values from two frames (camera from one, NPC
positions from the other), and the mix changes every frame, so outlines jump about as the camera or the player moves.

Frame sync draws each frame's overlay from the state the frame was recorded from, the way an overlay drawn inside the
frame would be:

```mermaid
sequenceDiagram
    participant Game as Game thread (endFrame detour)
    participant DLL as DLL writer and reader
    participant Java as Poll thread
    participant Render as Render thread (present detour)
    Game->>Game: tag the frame object at [device + recordingFrame]
    Game->>DLL: requested = tag, wake the writer
    DLL->>Java: DRAW {tag, 1}
    Game->>Render: original endFrame queues the frame
    Note over Game: holds, up to 10 ms, so its state stays put
    Java->>Java: read the game, draw, publish the slot with the tag
    Java->>DLL: FRAME_DONE {tag}
    DLL->>Game: done = tag, the game goes on
    Render->>Render: frame object at [device + renderingFrame] gives the tag
    Render->>Render: wait for done (if Java is still drawing), then take the slot with the tag
```

- **Turning it on.** `OverlayRenderer.draw` calls `GameSurface.setSync` on every poll: on while the surface is
  available, an overlay that follows the scene is added (one at `OverlayPosition.DYNAMIC`,
  `OverlayRenderer.followsScene`) and the `syncOverlays` setting is on (it is by default). Panels stay where they are
  whatever the camera does, so panels alone never make the game wait. With the hook connected, world layers draw
  through the draw list and add no overlay, so in the usual setup frame sync stays off. `setSync` sends `FRAME_SYNC`
  only when that changes, and only to a DLL whose STATUS has `FEATURE_FRAME_SYNC`. The DLL starts each connection with
  it off, and turns it off when the connection drops.
- **The game thread.** While sync is on and a surface is drawn, the endFrame detour reads the frame object at
  `[device + GlDevice.recordingFrame]`, gives it the next tag (`remember`, a ring of the last eight), stores the tag
  as requested and wakes the writer, which sends `DRAW {tag, 1}`. It then runs the original endFrame, which queues the
  frame, so the render thread starts on it while Java draws. Last, it waits on an event until `FRAME_DONE` reports
  that tag, sync turns off, or `FRAME_WAIT_MS` (10 ms) pass.
- **Falling behind.** After `MAX_FRAME_MISSES` (3) waits in a row run out, the detour stops waiting, and only waits
  again once Java has reported the frame before the current one. A Java that stalls or stops costs three slow frames,
  not every frame.
- **Java.** The request wakes the poll loop, which draws the frame while the game thread is held, so every read comes
  from one frame. `publish` writes the tag into the slot's header, and `finish` sends `FRAME_DONE`, drawn or not.
- **The render thread.** The present detour works out the device from its argument (minus `GlDevice.context`), reads
  the frame object at `[device + GlDevice.renderingFrame]` and looks up its tag. If Java was asked for that tag and
  hasn't reported it, the detour waits until it does or the game thread gives up on it. Then `takeFrame` takes the
  slot whose header carries the tag, and falls back to the newest published slot if none does.
- **Without a render thread.** The device presents right after endFrame, on the game thread. Both frame fields are 0
  then, so the lookup finds the newest tag, which is the frame being presented.

Two frame objects in the queue are what keep three slots enough. When Java writes the overlay for frame N+1, frame N
may still be waiting for its present, so its slot has to survive. It does, because Java only writes a slot that is
neither published nor being read. Frame N+2 can't be asked for until frame N's object comes back, after its present.

The cost is the game thread's wait: about the time Java takes to draw a frame, less whatever the render thread spends
on the frame meanwhile. An overlay inside the frame would cost the same. The **Keep in step with the game** setting
turns it off, and then overlays go back to following the presents.

The updater finds the four keys in `frames.py` (anchor class E, call-graph topology). appUpdate presents
`device + GlDevice.context` itself when there is no render thread, after comparing `[device + recordingFrame]` with 0.
endFrame is appUpdate's call before that present that takes the device and stores 0 to `[arg0 + recordingFrame]`.
The render loop is present's other caller: it stores the frame it pops to `[arg0 + renderingFrame]` and clears it
again.

| Key | 241.3 | Meaning |
|---|---|---|
| `functions.renderEndFrame` | `0xa4da00` | `void(GlDevice*, Task*)`: queues the recorded frame for the render thread, or runs it without one |
| `GlDevice.context` | `0x10` | The `GlContext` present takes, inside the device |
| `GlDevice.recordingFrame` | `0x1068` | The frame object the game thread records into |
| `GlDevice.renderingFrame` | `0x1070` | The frame object the render thread runs and presents |

### Compositing Rules

[`OverlayCompositor`](../../client/src/main/java/com/kraken/client/ui/overlay/OverlayCompositor.java) draws one frame.

- **Layers** draw in this order: `ABOVE_SCENE`, `UNDER_WIDGETS` (the default), `ABOVE_WIDGETS`, `ALWAYS_ON_TOP`.
- **Order inside a layer** comes from `OverlayManager.getOverlays()`. It sorts by position first, in the order of the
  `OverlayPosition` enum. Within one position, anchored overlays draw higher priority first, so they sit nearest the
  corner. Dynamic overlays draw higher priority last, so they sit on top. Priorities are `PRIORITY_LOW` 0 up to
  `PRIORITY_HIGHEST` 1.
- **Positions.** `DYNAMIC` overlays draw over the whole canvas, at the positions they work out. The anchors are
  `TOP_LEFT` (below the game's hovered-option text, a 20 px top gap), `TOP_CENTER`, `TOP_RIGHT`, `CANVAS_TOP_RIGHT`
  (the same corner and stack as `TOP_RIGHT`), `BOTTOM_LEFT` and `BOTTOM_RIGHT`. The gap from the edge is 5 px.
- **Stacks.** Anchored overlays at one corner stack with 2 px between them, placed by the size each drew last frame
  (`lastSizes`). Top anchors stack downwards, `BOTTOM_LEFT` stacks rightwards and `BOTTOM_RIGHT` leftwards.
- **Preferred locations.** An overlay the user moved sits at its preferred location, kept on the canvas by its last
  size.
- **Failures.** Each overlay draws on its own clipped copy of the graphics. An overlay that throws is logged once until it
  draws again. An overlay that draws nothing in a frame keeps its last size, so it doesn't jump to the corner for one
  frame.
- **Editing.** While the user is moving overlays, every movable overlay is outlined over the rest.

Placements the user sets are saved by `OverlayManager.saveOverlay` in the `overlays` settings group, as
`<name>_preferredLocation` and `<name>_preferredSize`. `add` reads them back. `Overlay.getName()` defaults to the class's
simple name (its full name for an overlay of a plugin from outside the client), so two overlays of one class share a
saved placement.

### The Overlay Surface

The surface is a named file mapping that Java creates and the DLL maps. A file mapping is a region of memory backed by
the page file that two processes can map at once. Java creates it with `CreateFileMapping`, named
`Local\KrakenOverlay-<pid>-<generation>`. The `Local` namespace keeps the name inside the user's session. The generation
goes up each time Java opens a mapping: on a framebuffer size change, and again after each connection. Each mapping gets
its own name, so the DLL never confuses the old one with the new one.

Layout, from [`GameSurface`](../../client/src/main/java/com/kraken/client/ui/overlay/GameSurface.java) and
[`surface.cpp`](../../client/src/main/native/kraken_hook/src/overlay/surface.cpp):

```text
offset  size            field        writer  meaning
0       4               magic        Java    "KOV1", 0x31564F4B
4       4               width        Java    pixels per row (W)
8       4               height       Java    rows (H)
12      4               slots        Java    3
16      4               published    Java    slot in bits 0-3, sequence from bit 4; 0xFFFFFFFF = none yet
20      4               reading      DLL     slot being uploaded, -1 = none
24      40              (reserved)
64      3 x 16          slot headers Java    per slot: u32 top, u32 bottom (rows that may hold pixels), u32 tag (the
                                             frame it was drawn for, 0 for none or while written), u32 sequence
112     16              (reserved)
128     3 x W x H x 4   pixels       Java    slot 0, slot 1, slot 2: premultiplied BGRA, top row first
```

The total size is `128 + 3 * W * H * 4` bytes. A 1920 x 1080 surface takes about 24 MB, and a 3840 x 2160 surface takes
about 100 MB. The DLL checks the magic, that width and height are at most 16384, that the slot count is 1 to 3, and that
the mapping's region is at least the size the header implies (`VirtualQuery`).

The pixels are premultiplied. Each colour channel is already multiplied by its alpha, so a half-transparent white pixel is
stored as half-white at half alpha. `TYPE_INT_ARGB_PRE` produces this format in Java. Java writes each pixel as a
little-endian int, so the bytes come out as B, G, R, A, which is the `GL_BGRA` upload format.

### Writing a Frame

`GameSurface.publish(pixels, width, height, top, bottom, tag)` runs on the poll thread:

1. It returns false unless `isAvailable()`. It also returns false for a bad size or a short pixel array.
2. If there is no mapping or the size changed, `open` makes a new mapping with a new generation, writes the header, and
   sends `SURFACE`.
3. `claimSlot` reads `reading`, and `freeSlot` picks the first of the three slots that is neither published nor being
   read. It clears that slot's tag, runs a full fence and reads `reading` again. If the DLL has started reading that
   slot meanwhile, it picks another.
4. It copies rows from `min(top, tops[slot])` to `max(bottom, bottoms[slot])`. That is this frame's band plus the rows the
   slot held before, which this frame clears. If the slot was empty, only the new band is copied.
5. It advances the sequence and writes the slot header: top, bottom, the sequence, and last the tag. Then `tops` and
   `bottoms`.
6. It stores `published` as `slot | sequence << 4` and runs a full fence.

The caller's image is zero outside the new band, and the copy covers the slot's old band. So each slot is zero outside its
own band. The DLL relies on that when it uploads only part of a slot.

A failure in `publish` logs `Could not hand the overlay to the game` once, until a publish succeeds.

### The Handshake Between Writer and Reader

Three slots let the writer fill one slot while the reader holds another, and the newest published slot waits. Neither
side takes a lock. Each side writes only its own word, `published` for Java and `reading` for the DLL.

```mermaid
sequenceDiagram
    participant Java as GameSurface on the poll thread
    participant Map as Shared mapping
    participant DLL as Present detour
    Java->>Map: pick a slot that is neither published nor reading
    Java->>Map: write the changed rows and the slot header
    Java->>Map: store published as slot plus sequence times 16
    Note over Java,Map: full fence
    DLL->>Map: read published
    DLL->>Map: store reading as the slot
    Note over DLL,Map: full fence, then read published again
    DLL->>Map: same value? upload the changed rows into the texture
    DLL->>Map: store reading as -1
    Java->>Map: the next publish reads reading before picking a slot
```

The DLL's side is in `takeFrame`. It picks a slot: with [frame sync](#frame-sync), the slot whose header carries the
tag of the frame being presented (the newest such, by sequence); otherwise, or if none does, the published one. It
claims the slot in `reading`, runs a full barrier, and checks the slot still holds that frame: the tag for a tagged slot,
`published` unchanged for the published one. If not, it releases `reading` and tries again at the next present. It skips
a slot and sequence the texture already holds. Otherwise it reads the slot's band and uploads it, releases `reading` and
records the slot and sequence as taken.

The two sides follow the Dekker pattern: each stores its word, puts a full fence between that store and its read of the
other's, and then reads. Java stores a cleared tag and reads `reading`; the DLL stores `reading` and reads the tag (or
`published`). So a slot the DLL has claimed is never one Java picks, and a slot Java is writing is never one the DLL
uploads. Java never writes the published slot, so a claim of the published slot only needs `published` to stay put.

### Adoption and Switching

`GameSurface` gives the DLL a surface in three steps:

1. **`SURFACE`**, `{u32 len, u8 2, u32 generation, u16 nameLen, name}`. Sent when `open` makes a mapping. An empty name
   stops drawing.
2. **Adoption.** `overlay::openSurface` on the reader thread checks the mapping and hands it to the present thread
   through an atomic exchange. The present thread takes it at its next present, in `adoptPendingSurface`. It unmaps the
   old view and marks the texture as needing a full upload.
3. **`FRAME`**, `{width, height, GL version, generation drawn}`. Sent by the writer thread whenever one of those values
   changes. `GameSurface.frame` keeps the size and GL version.

`GameSurface.isAvailable()` is true while a link exists, the framebuffer is at least one pixel each way, and the GL
major version is 3 or more. While it's true, the renderer draws into the game.

```mermaid
stateDiagram-v2
    [*] --> NotDrawn
    NotDrawn --> Drawing: link set and frame size and GL 3 known
    Drawing --> Drawing: framebuffer size changed, new generation
    Drawing --> NotDrawn: hook disconnects
    Drawing --> NotDrawn: framebuffer size 0 or GL below 3
    NotDrawn --> Drawing: size and GL return
```

The rules behind the diagram, all from `GameSurface`:

- **A pause.** A framebuffer size of 0 (no window, or an empty client area) makes `isAvailable` false. So does a GL
  major version below 3. The mapping stays open. When the size returns, drawing continues.
- **Disconnect.** `disconnected()` clears the link and the framebuffer size, and closes the mapping. The DLL's connection
  loop calls `stopSurface()` as the socket closes, so it stops drawing at its next present.

### The Present Hook

The present function is `present(GlContext*)`, which calls `SwapBuffers` on the context's device context. The DLL hooks
it once, from the handshake's `presentFn`. The DLL draws into the back buffer just before the original runs, so the
overlay is part of the frame the screen shows. Double buffering means the game draws into a back buffer while the front
one is on screen, and `SwapBuffers` swaps them. The present hook runs on whichever thread calls present. That is usually
the game thread, and it can be the GL device's render thread. The overlay's state is only touched on that thread.

```mermaid
flowchart TD
    detour["presentDetour"] --> adopt["adoptPendingSurface"]
    adopt --> ctx{"DC and GL context current"}
    ctx -->|"no"| orig["original present"]
    ctx -->|"yes"| frame["FRAME values: size, GL version"]
    frame --> usable{"surface open, not faulted, GL 3.0 or later, size above 0"}
    usable -->|"no"| gen0["generation 0"]
    usable -->|"yes"| draw["drawOverlay under SEH: save, upload, draw, restore"]
    draw -->|"drew and restored"| gen1["generation of the surface, 0 if GL setup failed"]
    draw -->|"fault"| off["overlay off until the game exits"]
    gen0 --> wake["wake the writer if FRAME changed"]
    gen1 --> wake
    off --> wake
    wake --> drawn{"a surface drawn and frame sync off"}
    drawn -->|"yes"| wakeDraw["wake the writer for DRAW"]
    drawn -->|"no"| orig
    wakeDraw --> orig
```

The detour also takes the [draw list's](#the-anchored-draw-list) batch for the frame it presents, and draws when
either the surface or the batch has something to show: the batch first, in the same save, draw and restore, then
the surface's frame over it.

What `drawOverlay` does, in order:

- **Context.** When the GL context changes, `overlayFrame` starts over, because the old objects belong to the old
  context. It reads the version from `glGetString(GL_VERSION)`, and `glGetIntegerv` for the profile mask on 3.2 and up.
- **Entry points.** `lookupGlFunctions` loads everything beyond GL 1.1 through `wglGetProcAddress`. Values 0, 1, 2, 3 and
  -1 count as missing. Below GL 3.0 the overlay is marked broken and draws nothing.
- **Shaders.** One program draws a full-screen triangle from `gl_VertexID`, and the fragment shader samples the texture
  with its v coordinate flipped, since rows run top down. The version line is `#version 330 core` on GL 3.3 and up,
  `150` on 3.2, and `130` on 3.0 and 3.1. The program has no vertex buffer; the vertex array object is empty.
- **Texture.** One `GL_RGBA8` texture the size of the surface. It is uploaded from `GL_BGRA`, with clamp to edge. Its
  filter is linear when the surface's size differs from the window's, and nearest otherwise.
- **Upload.** `takeFrame` runs the reader's handshake above. If the texture has no valid upload, it uploads the whole
  slot. Otherwise it uploads the union of the texture's old band and the slot's new band when the two overlap, and each
  band on its own when they don't. A header with `top > bottom` or `bottom > height` is treated as the whole slot.
- **Draw.** The draw binds framebuffer 0, sets the viewport to the window, turns off the switches the overlay doesn't
  want, and enables blending with `GL_ONE, GL_ONE_MINUS_SRC_ALPHA` for both colour and alpha. That is premultiplied
  "over": the result is `src + dst * (1 - src alpha)`. Then it draws three vertices. Nothing is drawn when the texture
  holds no rows, so an empty overlay costs no draw.

The client's GL state is saved first and restored after, under SEH guards. The table lists everything the draw changes.

| Saved and restored | Set for the draw |
|---|---|
| Current program, vertex array binding, array buffer binding | The overlay's program, its empty VAO (the draw list's own program, VAO and buffer) |
| Active texture unit, texture bound to unit 0, sampler on unit 0 | Texture on unit 0, sampler 0 unbound |
| Draw and read framebuffer bindings, draw buffer (only when it isn't `GL_BACK`) | Framebuffer 0, `GL_BACK` |
| Viewport | Full window |
| Scissor, depth, stencil, cull face, blend, sRGB, rasterizer discard, alpha to coverage, colour logic op | All off, except blend on |
| Blend functions and equations | Premultiplied over |
| Colour write mask | All channels |
| Polygon mode (only when it isn't fill) | Fill |
| Unpack alignment, row length, skip rows and pixels, pixel unpack buffer | 4, 0, 0, 0, no buffer |

A fault in the save, the draw or the restore turns the overlay off until the game process exits (`g_overlayFaulted`).
FRAME reports generation 0 from then on. A fault during the restore can leave some of the client's state unrestored.

`presentDetour` counts presents for FPS and DRAW, looks up the tag of the frame it presents (frame sync) and waits for
its overlay if need be, runs `overlayFrame` with the tag, wakes the writer while a surface is drawn without frame sync,
and then calls the trampoline to the original present. `overlayFrame` wakes the writer, through `ring::wakeWriter`,
when FRAME's values change. The writer sends `DRAW` for a new tag, or, without frame sync, when the present count moved
and a surface is drawn, before it drains the ring.

### Dev Tool Overlays

A dev tool draws over the game in two ways, and `DevToolManager` sends each where it belongs.

- **Marks on the scene** (a tile's outline, a label on an NPC, a line between two actors). The tool's `read` builds
  them as draw list items with `Marks.Builder`, tied to tiles, NPCs and players, and returns them from
  `DevTool.sceneItems`. After each poll, `DevToolManager` gives every showing tool's items to one draw list
  layer, so the DLL places them in every frame: between two polls (150 ms apart) the marks still follow the camera,
  and a mark on an actor follows the actor. A new NPC gets its mark at the next poll.
- **Marks on the screen** (an info panel, an interface component's outline). The tool paints them in `paintOverlay` and returns true from `paintsScreen`. `DevToolManager`
  adds one `Overlay` (named `DevTools`, placed at the canvas's top-left corner with a preferred location,
  `OverlayLayer.ALWAYS_ON_TOP`, not movable) to the `OverlayManager` while the API is attached and a screen painting
  tool has its overlay on. It isn't `OverlayPosition.DYNAMIC`, so it never turns frame sync on. It goes through
  `OverlayRenderer` and `GameSurface` like a plugin's overlay, so `paintOverlay` runs on the poll thread, in canvas
  pixels.

The [dev tools guide](../dev-tools.md) describes the behaviour for users.

### Frame Rates and the Cap

- **The game's rate.** The DLL counts presents when the present hook is live, and frame steps otherwise. About once a
  second, the writer sends `FPS`, with regs RCX = frames since the last one, RDX = microseconds since it, R8 = the cap in
  force and R9 = 1 if presents were counted. The writer's wait has a one-second timeout, so FPS goes out about once a
  second even when nothing else wakes it. `NativeEventServer` passes RCX and RDX to `FrameRates.gameFrames`.
- **Staleness.** `getGameFrameRate` is NaN after 3 s without a report, and after a disconnect. `FpsOverlay` shows a dash
  for NaN.
- **Draw requests.** With frame sync, the writer sends `DRAW` with each frame's tag; without it, with the present
  count after each present it sees while a surface is drawn. Either way Java draws a frame per game frame (see the
  frame pipeline above).
- **The overlays' rate.** `FrameRates.overlayFrameDrawn` runs for each frame handed over. The `RateMeter` counts events
  over one-second windows, and resets after a pause of more than a second.
- **The readout.** `FpsOverlay` shows `Game` and `Overlays` rows at the top centre of the game, when `showFps` is on. It
  is off by default.
- **The cap.** `FrameRates.updateLimit` holds the game to `max(1, unfocusedFps)`, default 20, when no Kraken window is
  active and `limitUnfocusedFps` is on. Otherwise it runs free. Focus is read after a 250 ms settle timer, so moving
  between two Kraken windows doesn't count as unfocused.
- **Sending the cap.** Each change goes to every listener, and `NativeEventServer.sendFrameLimit` sends `FRAME_LIMIT`
  when the connection's STATUS reports the calls and frame-rate bits.
- **Pacing in the DLL.** `paceFrame` runs before the calls. Each frame step may start one interval (`frequency / fps`
  ticks) after the last one. It waits on a high-resolution waitable timer, where Windows has one, and on the cap-changed
  event, so lifting the cap takes effect at once. A step more than one interval late restarts the schedule, so frames
  don't bunch up. A cap above 1000, or 0, means no cap. Each connection starts uncapped, and a dropped socket lifts the
  cap.

### Moving Overlays

[`OverlayEditor`](../../client/src/main/java/com/kraken/client/ui/overlay/OverlayEditor.java) reads Alt every 30 ms on the
EDT. It starts editing when Alt is held, a Kraken window is active, the game view is showing, and at least one movable
overlay is drawn. Then it lays a nearly clear window (alpha 1) over the game, which catches the mouse where the movable
overlays are. The compositor outlines each movable overlay. The one under the pointer is outlined more strongly, and the
one being resized in magenta.

The editor learns where overlays were drawn from `frameDrawn`, which `OverlayRenderer.compose` calls after every frame. So
moving needs nothing beyond the frame. A drag or resize is saved with
`OverlayManager.saveOverlay` when the button is released. Only panels can be resized. Dynamic overlays, such as labels
over NPCs, can't be moved.

## The Anchored Draw List

Overlays are drawn by Java, so a frame's overlay is only as current as Java's last read of the game. Frame sync makes
the game wait for each one, and the wait costs frames. The draw list splits the work instead. Java says what to
draw: shapes, sprites and text, each tied to an NPC, a player or a world tile. In every frame, the DLL works out
where they go, from the state that frame was recorded with, and draws them into the frame. Items stay on the scene
while the camera, the player or an NPC moves, and the game never waits for Java. Java only sends the list again when
it changes.

```mermaid
sequenceDiagram
    participant Plugin
    participant Layer as WorldLayer
    participant List as DrawList
    participant Reader as DLL reader thread
    participant Game as Game thread (endFrame detour)
    participant Render as Render thread (present detour)
    Plugin->>Layer: set(tiles, items) each client tick
    Layer->>List: layer.set(items)
    List->>Reader: DRAW_SPRITES (new images), then DRAW_LIST
    Reader->>Reader: copy sprites into the atlas, stage the items
    loop every frame
        Game->>Game: take staged items, read the camera, the actors and the ground
        Game->>Game: project, build triangles, publish the batch keyed by the frame object
        Game->>Render: original endFrame queues the frame
        Render->>Render: take the batch for the frame it presents, upload changed atlas rows, draw
    end
```

### The Java Side

[`DrawList`](../../api/src/main/java/com/kraken/api/draw/DrawList.java) is `Client.getDrawList()`. It follows the
shape of [entity visibility](entity-visibility.md): plugins hold layers, the list is sent whole when it changes and
when the hook connects, and `GameSession.flushWrites()` flushes it at the end of each pass of the client thread.

| Type | Role |
|---|---|
| `DrawLayer` | One plugin's items. `set` replaces them (setting the same items sends nothing), `clear` empties the layer, `close` removes it |
| `Anchor` | What an item is tied to. `npc` and `player`: where the actor is drawn (its fine position, the centre of its footprint). `npcTile` and `playerTile`: the centre of the tile the server put it on (the south-west tile of a large NPC). `tile`: the centre of a world tile, drawn only while the player is on its plane (`onAnyPlane` drops that). `local`: a point of the scene, kept as its world tile and its place in the tile. `offset` shifts the point along the ground and `lift` raises it, in local units |
| `DrawItem.TileArea` | A rectangle of 1 to 64 tiles centred on the anchor, its corners on the ground: an outline of a given width in canvas pixels, then a fill over it |
| `DrawItem.Path` | A line through 2 to 256 points, each a shift from the anchor and following the ground. Open, or closed and optionally filled (convex only) |
| `DrawItem.Line` | A straight line between two anchors, each end raised by its anchor's lift |
| `DrawItem.Sprite` | An image placed at the projected anchor, pixel for pixel, with an offset in framebuffer pixels |
| `DrawItem.Text` | A line of text at the projected anchor: a `DrawFont`, a colour, an effect (none, shadow, outline), which point of the baseline sits on the anchor (left, centre, right) and an offset in canvas pixels |

An actor is named by its index and something that tells it from a later actor at that index: an NPC's creation
cycle, or the low 32 bits of a player's address. A tile is named by its world coordinates, so its items survive a
scene rebuild without being sent again; the DLL subtracts the frame's map base.

Layers draw in the order they were taken. Every layer's shapes are drawn first, then every sprite and text over
them. The list holds at most 8,192 items and 65,536 path points and characters between them (a warning is logged
once, and the rest are left out). Images are matched by identity. The first time one is used, `AtlasPacker` gives it
a place in the atlas: shelf by shelf, a pixel apart, below the white corner. Its pixels go out premultiplied, before
the list that uses them. Space isn't reused while the hook stays connected. Once the atlas is full, a warning is
logged and sprites and texts that don't fit are left out. A reconnect forgets every placement and sends everything
again. A send that fails does the same at the next pass, since the hook's state is then unknown.

**Text.** A [`DrawFont`](../../api/src/main/java/com/kraken/api/draw/DrawFont.java) turns each character into a small
white image the first time the character is used, cropped to the pixels it touched. `DrawList` lays a text out
itself, one character after another in whole framebuffer pixels, and sends the text as a row of glyph references:
each glyph's place in the atlas and its position relative to the anchor. The DLL multiplies each glyph by the text's
colour, and draws black copies first for a shadow or an outline. So a text that changes (a countdown, an item's
quantity) sends no new pixels once its characters are in the atlas, and the atlas holds a font's characters, not
every string drawn. The font's size is in canvas pixels; `DrawFont.of(font, scale)` draws the characters at the
game's pixel scale (framebuffer pixels per canvas pixel), so text is sharp on a scaled interface, and hands out one
object per font and scale, which is what makes the same text in the same font the same item from one pass to the
next. Text isn't kerned.

### World Layers

Plugins don't use `DrawList` directly. They take a
[`WorldLayer`](../../client/src/main/java/com/kraken/client/ui/overlay/WorldLayer.java) from the session's
[`WorldOverlays`](../../client/src/main/java/com/kraken/client/ui/overlay/WorldOverlays.java) and call
`set(tiles, items)`, usually on every `ClientTick`. A layer takes two kinds of thing: `TileMark`s (one world tile
with an outline and a fill) and draw list items. `WorldOverlays.createLayer()` takes no arguments. No setting chooses
how things are drawn.

```mermaid
flowchart TD
    set["layer.set(tiles, items)"] --> shown{"game logged in"}
    shown -->|"no"| nothing["draw nothing, unlight the tiles"]
    shown -->|"yes"| gametiles{"the mapping has tile highlights"}
    gametiles -->|"yes"| channels["TileHighlighter: a tile highlight channel per style"]
    channels -->|"styles with no free channel"| rest
    gametiles -->|"no"| rest["tiles become one-tile areas, ahead of the items"]
    rest --> drawlist["DrawLayer.set: placed by the DLL every frame"]
```

- **Tiles as game highlights.** [`TileHighlighter`](../../client/src/main/java/com/kraken/client/ui/overlay/TileHighlighter.java)
  groups the marks by style and holds one `TILE` highlight channel per style, taken when a style is first needed and
  released once no tile uses it. The game draws them in its scene: under the interface, behind walls
  (`alwaysOnTop` stays off), at no cost per frame. A channel has one colour, so the fill takes the outline's colour at
  the fill's opacity, and the width is rounded to whole pixels, at most 16. Of the 32 channels per category, a style
  that finds none free is handed back and drawn by the draw list instead. The client drops highlights when the map
  rebuilds; the layer draws nothing while the game isn't `LOGGED_IN`, which releases the channels, and lights the
  tiles again once it is.
- **Labels** use `WorldLayer.font()`: the overlay font's bold weight at the overlay font size, at the game's pixel
  scale.

The plugins that draw on the scene all work this way: NPC Indicators (tiles, names, respawn timers), Ground Markers
and Tile Indicators (tiles as `TileMark`s, labels as text), Ground Items (lines of text stacked over a tile, tiles as
`TileMark`s) and Object Markers (names).

### Resolving Items in the Frame

`drawlist::resolve` runs at the start of the endFrame detour, on the game thread, for every frame, before the frame is
queued. That is the moment frame sync reads the game from, so the state is the frame's own. Without a render thread
the present runs inside endFrame, and the batch is ready by then too.

1. It takes the items the last `DRAW_LIST` staged, if the reader thread isn't holding them (a try-lock, as
   [visibility](entity-visibility.md) does).
2. It reads the top-level world, its scene, plane and base tile, and the camera: the same reads as
   `Client.getCameraProjection`.
3. For each item, it finds the anchor's point (`anchorPoint`). An actor is looked up by index in the world's NPC or
   player hash map (as `StructReader.hashGet` does) and checked against its creation cycle or address; its point is
   `Actor.fineX/fineZ`, or `Actor.pathX/pathZ` for the server tile. A tile's point is its world coordinates less the
   base, and it is skipped unless its plane is the one shown. The shift is added, and a point outside the scene
   (`World.width/height`) is skipped. Items that share an actor look it up once.
4. Each point of a shape takes the ground height under it, just inside the scene for a point past its edge, as
   `Perspective.getCanvasTileAreaPoly` does. The ground height is `ActorReader`'s: bilinear between the tile's
   corner heights, from the level above under a bridge. Each point is projected with `CameraProjection.project`'s
   arithmetic, kept in floats rather than truncated, so items move smoothly.
5. A tile area or a closed path with a point behind the camera is left out. An open path or a line is cut where it
   passes behind the camera (`strokeClipped`, 50 local units in front of the eye), so a long line doesn't vanish
   because one end is behind the viewer.
6. It builds triangles in window pixels. A line is a miter-joined band one pixel wider than the line on each side,
   with each vertex's distance across it, so the shader can fade the edge. A fill goes over its outline, as a fan.
   A sprite or a glyph is two triangles whose corners all sit on the projected anchor and carry their offset from
   it. Shapes go into the batch first, then sprites and texts.
7. It publishes the batch, with the window size and the atlas version its sprites and glyphs need, into the oldest
   of four slots, keyed by the frame object at `[device + GlDevice.recordingFrame]`. A frame with nothing to draw
   publishes an empty batch, so items that were cleared don't stay on screen.

Every read goes through the DLL's guarded reads; a bad pointer leaves the item out. Only the top-level world is
searched, so an actor in a sub-world (on a boat, say) isn't found and its items draw nothing.

### Drawing at the Present

The present detour looks up the frame object at `[device + GlDevice.renderingFrame]` (`frames::presentingFrame`) and
takes the batch keyed by it, or the newest one if none is. Slots older than the one taken are dropped, since their
frames won't be presented. [`overlay/batch.cpp`](../../client/src/main/native/kraken_hook/src/overlay/batch.cpp) then
draws it inside the same save, draw and restore as the overlay surface, before the surface's frame, so panels go over
it:

* **Atlas.** A 1024 × 1024 `RGBA8` texture with linear filtering. The rows sprites changed are copied out of the
  DLL's copy under a try-lock, then uploaded. A new GL context uploads the whole atlas. A batch's sprites and texts
  are drawn once the texture holds the atlas version the batch needs, and only its shapes until then.
* **Shader.** One program (GLSL 330, 150 or 130, as the surface's). Positions are scaled from window to framebuffer
  pixels by a uniform. A sprite's or glyph's corners put its anchor on a whole pixel and add their offset, so labels
  draw texel for pixel. The colour is `texture × vertex colour × coverage`, where the coverage fades a stroke over
  the pixel past its half width. Untextured triangles sample the atlas's white corner, and a glyph's vertex colour is
  its text's colour.
* **State.** Its own VAO and vertex buffer, streamed with `glBufferData` each frame, and the atlas on texture unit 0.
  The saved and restored state now includes the `GL_ARRAY_BUFFER` binding.

The DLL keeps the atlas when the connection drops and drops the items, so the next frame draws nothing. The batch is
drawn over the finished frame, so draw list items cover the game's interface and are never hidden by walls; a tile
drawn as a game highlight is inside the scene.

## Failure Handling

| Condition | What happens | Log |
|---|---|---|
| The DLL can't be injected, or can't set up a feature | The attach fails, so nothing draws ([native hook](native-hook.md#failure-handling) lists the messages) | `Could not inject the native hook into osclient.exe` (SEVERE) |
| Mapping lacks the manager, the config fields or the configure function | `Highlights` sends nothing | None |
| Hook connected, a batch has failed or skipped calls | Warning from `CALLS_DONE`. State is kept | `Native event hook: N of the calls in batch B faulted or were skipped (R ran)` (WARNING) |
| Send fails on the socket | State kept and re-applied on reconnect | `Could not send highlights to the native hook` (WARNING, once per connection) |
| Hook drops | Highlights stop (`invoker` null) and overlays stop. The DLL stops drawing at its next present. The next connection gets every hook again, and the highlights and draw list are sent again | `Native event hook disconnected; it connects again within a second.` (INFO) |
| Surface can't be created or sent | `publish` returns false and nothing is drawn | `Could not hand the overlay to the game` (WARNING, once until a publish succeeds) |
| GL fault in the present hook | Overlay off until the game exits | None. The DLL logs nothing |
| GL below 3.0 | `GameSurface.isAvailable()` is false, so nothing is drawn and Java never sends `SURFACE` | None |
| GL 3.0 or 3.1 with a shader that doesn't compile | The DLL can't draw the overlay for that GL context | None |
| Overlay frame throws | Logged, and the next frame is tried | `Drawing the overlays failed` (WARNING, once until a frame succeeds) |
| One overlay throws | That overlay is skipped, the others draw | `Overlay <name> failed to draw` (WARNING, once until it draws again) |
| Native hook connection fails | The connection is dropped and the hook reconnects. Calls queued are dropped | `Native event hook connection failed` (WARNING) |
| More than 8,192 draw list items | The rest are left out | `More than 8192 draw list items; the rest aren't drawn` (WARNING, once) |
| More than 65,536 path points and characters | The items from there on are left out | `More than 65536 draw list path points and characters; the rest aren't drawn` (WARNING, once) |
| Draw list atlas full | Sprites and texts that don't fit are left out until the hook reconnects | `The draw list's sprite atlas is full; new sprites and characters aren't drawn until the native hook reconnects` (WARNING, once) |
| Every tile highlight channel is taken | The styles that found none are drawn by the draw list instead | None |
| Hook drops while world layers draw | The layers keep their state: highlights and draw list items are sent again on reconnect | None |
| The draw list's shader doesn't compile | Batches aren't drawn for that GL context; the overlay surface is unaffected | None |

Under MinGW the SEH guards are no-ops ([`guard.h`](../../client/src/main/native/kraken_hook/src/core/guard.h)). A fault in
a client call or a GL draw then crashes the game instead of turning the feature off. Build with MSVC for anything beyond
local testing.

## Timing and Limits

| Value | Where | Meaning |
|---|---|---|
| 20 ms | `GameSession.POLL_INTERVAL_MS` | Poll loop period, which also runs the frame listener |
| 250 ms | `GameSession.EVENT_POLL_MS` | Event read safety interval |
| 150 ms | `GameSession.RENDER_INTERVAL_MS` | Poll listener period (dev tools) |
| 240 fps, 1 to 240 | `KrakenConfig.overlayFrameRate` | Cap on the frames nothing waits on. Frames follow the game's presents up to it (`OverlayRenderer.MAX_FRAME_RATE`, 240) |
| 10 ms | `protocol.h` `FRAME_WAIT_MS` | Longest the game thread (and the present) waits for a frame's overlay |
| 3 | `protocol.h` `MAX_FRAME_MISSES` | Waits in a row that may run out before the game stops waiting for Java |
| 8 | `frames.cpp` `TAGGED` | Recent frames whose tags the present can look up |
| 3 s | `FrameRates.GAME_STALE_NANOS` | Age at which the game's rate reads as unknown |
| 250 ms | `FrameRates.FOCUS_SETTLE_MS` | Focus settle before the cap follows it |
| 20 fps, 1 to 50 | `KrakenConfig.unfocusedFps` | Cap while unfocused |
| 30 ms | `OverlayEditor.POLL_MS` | Alt check period |
| 1 s | `NativeEventServer.EXIT_FLUSH_MS` | Wait for the last `CALLS_DONE` on exit |
| 4096 | `calls.cpp` `MAX_PENDING_CALLS`, `MAX_PENDING_BATCHES` | Queued calls and queued batches |
| 4096 bytes | `protocol.h` `SCRATCH_SIZE` | Scratch block each batch shares |
| 8 | `NativeCall.MAX_ARGS`, `MAX_ARGS` in `protocol.h` | Arguments per call |
| 65535 bytes | `NativeCall.MAX_DATA` | Data block per call |
| 16384 | `protocol.h` `SURFACE_MAX_SIDE` | Largest surface side the DLL opens |
| 1000 | `protocol.h` `MAX_FRAME_LIMIT` | Cap above this means no cap |
| 8192 | `protocol.h` `MAX_DRAW_ITEMS`, `WireDrawList.MAX_ITEMS` | Draw list items |
| 65536 | `protocol.h` `MAX_DRAW_POINTS`, `WireDrawList.MAX_POINTS` | Path points and text glyphs over a whole list |
| 256 | `protocol.h` `MAX_PATH_POINTS`, `MAX_TEXT_GLYPHS`; `DrawItem.Path.MAX_POINTS`, `DrawItem.Text.MAX_LENGTH` | Points of one path, characters of one text |
| 50 local units | `drawlist.cpp` `NEAR_DEPTH` | How far in front of the eye an open line is cut |
| 16 pixels | `TileHighlighter.MAX_WIDTH` | Widest tile outline asked of the game |
| 1024 × 1024 | `protocol.h` `DRAW_ATLAS_SIZE`, `WireDrawList.ATLAS_SIZE` | The draw list's sprite atlas, 4 MB |
| 4 | `drawlist.cpp` `SLOTS` | Resolved batches waiting for their present |
| 64 | `DrawItem.TileArea.MAX_SIZE` | Tiles a tile area spans along each side |
| 1000 ms | `ring.cpp` `waitForData` | Writer wakes at least once a second |

## Testing

Java tests, run with `./gradlew :api:test` and `./gradlew :client:test`:

| Test | Covers |
|---|---|
| [`HighlightsTest`](../../api/src/test/java/com/kraken/api/highlight/HighlightsTest.java) | Channel allocation, every style field's offset, each target's arguments, diffs in `set`, names as short strings, reconnect re-apply, broken connections, `releaseAll`, a mapping without the keys |
| [`NativeCallTest`](../../api/src/test/java/com/kraken/api/internal/invoke/NativeCallTest.java) | Aligned data copies in one block, scratch offsets, packing of indirect offsets, value semantics, the eight-argument limit |
| [`NativeProtocolTest`](../../client/src/test/java/com/kraken/client/callback/NativeProtocolTest.java) | The byte framing of `CALLS`, `SURFACE`, `FRAME_LIMIT`, `DRAW_SPRITES` (split under the frame limit), `DRAW_LIST`, the script block and the draw block (against every bundled mapping), and parsing of raised and script events |
| [`DrawListTest`](../../api/src/test/java/com/kraken/api/draw/DrawListTest.java) | NPC, player, tile and local anchors, sending on connect and reconnect and not when unchanged, layer order and closing, paths and lines, a text's glyphs (each character sent once, alignment, offset, scale, effect), images placed once, premultiplied and sent before the list, resending after a failed send, the atlas-full, item and point caps |
| [`AtlasPackerTest`](../../api/src/test/java/com/kraken/api/internal/draw/AtlasPackerTest.java) | Shelves, gaps, the reserved rows, a full atlas, reset |
| [`WorldLayerTest`](../../client/src/test/java/com/kraken/client/ui/overlay/WorldLayerTest.java) | Where tiles and items go (game highlights, draw list, logged out), closing; a tile mark's highlight style, a channel per style and the styles handed back when none is free |
| [`MarksTest`](../../client/src/test/java/com/kraken/client/ui/devtools/tools/MarksTest.java) | The items the dev tools' marks become: tiles, actors, edges, corners, labels, air points, markers |
| [`NpcDrawItemsTest`](../../client/src/test/java/com/kraken/client/plugins/npchighlight/NpcDrawItemsTest.java) | The tile areas NPC Indicators draws for each tile style, the tiles for a hull the game can't draw, the respawn countdown |
| [`GroundMarkerPluginTest`](../../client/src/test/java/com/kraken/client/plugins/groundmarkers/GroundMarkerPluginTest.java) | Which marks are drawn (plane, distance), and the tiles and labels they become |
| [`GameSurfaceTest`](../../client/src/test/java/com/kraken/client/ui/overlay/GameSurfaceTest.java) | GL 3 and framebuffer requirements, the first frame, slot choice, slot reuse clearing rows, a new size making a new generation, a disconnect closing the mapping, draw requests, frame sync changes, `finish`, slot tags and sequences, leaving a slot the DLL starts reading. Uses a fake `RegionFactory`, not Win32 |
| [`OverlayRendererTest`](../../client/src/test/java/com/kraken/client/ui/overlay/OverlayRendererTest.java) | Finding the rows with pixels, the frame schedule at poll and game frame rates, the cap, restarts, clearing rows, that only an overlay placed over the scene asks for frame sync |
| [`OverlayCompositorTest`](../../client/src/test/java/com/kraken/client/ui/overlay/OverlayCompositorTest.java) | Anchors and stacks, layers and priorities, failing overlays, editing outlines, the shared top-right stack |
| [`OverlayManagerTest`](../../client/src/test/java/com/kraken/client/ui/overlay/OverlayManagerTest.java), `OverlayDragTest` | Saved placements, reset, drag and resize geometry |
| [`FrameRatesTest`](../../client/src/test/java/com/kraken/client/FrameRatesTest.java) | The one-second meter, the game rate, the unfocused cap |

Updater tests, run from `updater/` with `uv run python -m unittest discover -s tests -t .` under WSL:

- `DrawTests` in [`test_units.py`](../../updater/tests/test_units.py) runs `highlight_script_ops` and
  `highlight_config_fields` over miniature code. It checks the script-op names, a refused case that disagrees with the
  Lua handler, and the config field offsets.
- `tests/test_golden.py` checks the accepted 241.3 values in [`241.3.golden.json`](../../updater/corpus/241.3.golden.json).
  It skips unless the build's binary and `program.db` are cached. A skip isn't a pass.

The client's tests can use the API's `GameFixture` and `FakeMemory` (`client/build.gradle` adds the API's test
output), which is how `MarksTest` reads a scene.

Not covered by any automated test: the DLL (there are no C++ tests, so the draw list's resolving and drawing too), the
GL draw, the present hook, the Win32 mapping
calls in `MappedRegion`, `FpsOverlay`, and the Alt editor's window. To test a new surface behaviour, pass a fake
`RegionFactory` to `GameSurface`, as `GameSurfaceTest` does.

## Known Gaps and Live Checks

Code gaps, found by reading the code against this page:

1. **A batch dropped by the batch limit gets no `CALLS_DONE`.** `calls::queue` skips the push when 4096 batches are
   already queued, and the batch isn't counted as skipped either. A batch over the call-count limit is still answered.
2. **A batch that alone exceeds 4096 pending calls is refused whole.** `queue` checks the queued total plus the batch,
   and Java never splits a batch. `setInvoker` sends the whole reconnect as one batch, so a very large set of highlights
   is refused on reconnect. Java logs the skipped count from `CALLS_DONE`. Reaching the limit takes a very large set of
   targets.
3. **`Highlights.releaseAll()` has no caller.** Its Javadoc says the client calls it as it shuts down. Shutdown relies on
   the plugins releasing their channels, followed by the one-second flush.
4. **The protocol names differ.** `protocol.h` calls the bits `FEATURE_PUMP` and `FEATURE_PRESENT`. Java calls them
   `FEATURE_CALLS` and `FEATURE_OVERLAY`. The values match.
5. **Without frame sync, an overlay that follows the scene trails it.** It is drawn from whatever state the game is
   in after a present and shown at the next one. World layers use the draw list instead.
6. **A slow overlay slows the game.** With frame sync, each frame waits for Java, up to 10 ms.
7. **The draw list is drawn over the finished frame.** Its items cover the game's interface and menus and are never
   hidden by walls. Drawing between the scene and interface passes needs a hook point that hasn't been found.
8. **A game tile highlight has one colour.** A tile's fill takes its outline's colour, so Ground Markers' black fill
    and Tile Indicators' own fill colours are only kept for tiles that find no highlight channel.
9. **The draw list only looks in the top-level world.** An actor in a sub-world draws nothing.

Live checks still pending. Each of these needs a running client, and none is covered by a test:

- Highlights appear on the next frame, on the login screen too. Each category lights the right thing: NPCs by index and
  creation cycle, players by name, locs and objs by id and tile. Styles change live. `ignoreRebuild` survives a map
  rebuild. Logout clears or keeps them as expected.
- The present hook runs with the context current on both the direct path and the render-thread path. The overlay lines
  up in fixed, resizable and stretched windows, and with UI scaling.
- The GL 3.0, 3.1 and 3.2 shader paths. A 3.2 context uses the `150` shader, and 3.0 and 3.1 use `130`.
  Each should draw the overlay.
- Surface cost: upload time per frame at 1080p and 4K, and that an empty overlay costs nothing.
- Frames per present: with Show FPS on, Overlays matches Game up to the cap, and a moving camera shows no judder.
- Frame sync: tile and NPC outlines stay on their tiles while the camera turns and the player walks; the game's frame
  rate with and without it; the render thread path (frame objects at `renderingFrame`) and the path without one.
- The Game FPS readout matches the game's own counter, and the cap holds the game at the rate asked, lifts on focus,
  and leaves logic and highlights working while held.
- Alt-drag with the surface: Alt is seen while the game has the keyboard, a click on an overlay leaves the game focused,
  and a dragged overlay stays under the pointer with UI scaling.
- Draw list: NPC Indicators' tiles and names stay on the scene while the camera turns, zooms and the player walks.
- Draw list: a walking NPC's tile against its model. A tile that steps while the model glides would mean the client
  smooths models between client cycles and `Actor.fineX/fineZ` change only once a cycle.
- Draw list: the game's frame rate with world layers drawing, against the same with the plugins off.
- Draw list: resize, stretched mode and UI scaling; login, logout and world hops; an NPC despawning (its items go the
  same frame); about 50 highlighted NPCs; a hook reconnect (sprites and items sent again).
- Draw list, new anchors: a player anchor follows the player (and the low half of its address tells two players at
  one index apart), a tile anchor stays on its tile across a scene rebuild and disappears on another plane.
- Draw list, new items: text is sharp and placed as the overlay placed it, with its shadow or outline; a long line
  (the dev tools' map square borders) is cut at the camera instead of vanishing or streaking across the screen.
- Tile highlights: Ground Markers' and Tile Indicators' tiles appear inside the scene, in the right colours, and
  come back after a scene rebuild, a logout and a hop; the hovered tile keeps up with the mouse.
- Dev tools: the NPC, player, object and tile flag marks stay on the scene while the camera moves.
