# CLAUDE.md

Guidance for Claude Code in this repository.

## What this is

Tooling for the official native Old School RuneScape client (`osclient.exe`, x64 C++, Windows). Three modules share one
contract, `api/src/main/resources/mappings/<version>.json`:

- `updater/` (Python, uv): statically analyses a client build (via a Ghidra export) and writes that mapping.
- `api/` (Java 21): attaches to the running client and reads game state with `ReadProcessMemory` along the mapping's
  offset chains. `GameSession.client()` is a RuneLite-shaped API whose getters replay what the client's Lua plugin API
  (`osrs.ClientOp`, `osrs.ClientState`…) reads.
- `client/` (Java 21 Swing + Guice): launches and embeds `osclient.exe`, injects `kraken_hook.dll` (native events,
  in-game drawing, native calls), and hosts plugins and dev tools. The hook is required: there is no path that works
  without it, so never add one (no "while the hook isn't connected" branch, no second way to draw or to read events).

## Commands

From the repo root (Gradle provisions JDK 21):

```bash
./gradlew :api:test --tests 'com.kraken.api.ClientTest'   # one class; append .methodName for one method
./gradlew :client:test                                    # headless
./gradlew :client:run --args="[osclient.exe] [--plugin <class>] [--developer-mode]"   # exe defaults to the Jagex Launcher install
./gradlew :client:buildNativeHook                         # kraken_hook.dll; also runs on every client build (-x buildNativeHook: tests only, such a client can't attach)
./gradlew :api:generateGameval [-PgamevalCommit=<sha>]    # regenerates com.kraken.api.gameval; never edit it by hand
./gradlew :client:packageZip                              # Kraken.exe + jlink'd Java 21 (jpackage), zipped; packageRelease adds the installer (WiX 3)
./gradlew publishToMavenLocal                             # com.github.kraken:kraken-native-{api,client} into ~/.m2, for plugins built against a checkout
./gradlew -p examples/example-plugin runKraken            # standalone plugin project (own settings.gradle): released client from Maven, launcher source set
```

`version.txt` holds the release line (`settings.gradle` makes local builds its `-SNAPSHOT`). `.github/workflows/build.yml`
tests and packages on every push and pull request (Windows runner), and every push to `master` publishes a GitHub
release: the first of a line is `version.txt`'s version, then each is the next patch above the highest `v<major>.<minor>.*`
tag (`.github/scripts/release-version.sh`, `docs/developer/releasing.md`). It also uploads both jars, staged by
`gradle/publishing.gradle` in `build/maven-repo`, to https://repo.kraken-plugins.com (SeaweedFS; secrets
`SEAWEED_*`), which sideloaded plugins compile against; the client's `api` dependencies (the API, Guice) reach them.
Before that, `.github/scripts/publish-mappings.sh` signs each bundled mapping (Ed25519, secret `MAPPINGS_SIGNING_KEY`,
whose public half must be in `RemoteMappings.PUBLIC_KEYS`) and commits it to the `published-mappings` branch as
`v<format>/<sha256>.json` + `.sig`, never deleting a file; `--dry-run` prints what it would do.
The packaged runtime has only the JDK modules jdeps finds plus `extraModules` in `client/packaging.gradle`: add one
there when a dependency needs a module only by reflection.

System properties: `kraken.mappings=<dir>`, `kraken.settings=<file>` (default `~/.kraken-native/settings.properties`),
`kraken.hook.dll=<path>`, `kraken.hook.projectileStep=true`.

From `updater/`:

```bash
uv run python -m unittest discover -s tests -t .
uv run python -m unittest tests.test_units.X86Parse       # one class; append .test_name for one method
uv run native-updater lint                                # validate spec YAML
uv run native-updater run --binary <osclient.exe> [--previous ../api/src/main/resources/mappings/<old>.json]
uv run native-updater bindings --binary <osclient.exe> --table osrs.IfType
uv run native-updater sql --binary <osclient.exe> "<SQL over program.db>"
uv run native-updater fetch --dest <dir> [--environment production-last | --catalog <id>]   # a build from the Jagex CDN
uv run native-updater report --mapping <new>.json --previous <old>.json --exit-code <code>  # a run as a PR description
```

`.github/workflows/native-mappings.yml` maps new builds on its own: the n8n Native Client Watch (kube-services) polls the
Jagex CDN's `osrs-win/alias.json` and dispatches it with the new production catalog; it fetches the build, runs Ghidra
and `run --previous` on ubuntu-latest, keeps each build's binary, export and `analysis.json` in the Actions cache for
the next build's carry-forward, and opens a `native-mappings/<version>` pull request with the `report`
(`docs/developer/mapping-ci.md`, including seeding that cache from a local run).

`run` exits 0 if every P0 key is PROVEN/ANCHORED and none is FAILED/NEEDS_REVIEW, 1 on acquisition failure or crash, 2
if the mapping was written with keys left out or a P0 key only INFERRED. Other subcommands: `updater/README.md`.

### Platform

- Java and the client run on Windows. Building `kraken_hook.dll` (CMake 3.25+, via `client/native-hook.gradle`) needs
  Visual Studio's C++ tools or MinGW g++; see `client/src/main/native/kraken_hook/README.md`. Java tests use fakes and
  run headless. Run Ghidra `export` from Windows.
- `updater/` runs under WSL. Invoke `uv` through its shell function there, which sets
  `UV_PROJECT_ENVIRONMENT=.venv-linux` under `/mnt/*` so Windows' `.venv` survives.
- `tests/test_golden.py` skips unless the corpus build's binary and `program.db` are cached in `~/.kraken-native` (from
  WSL: the Windows profile's). Report a skip as skipped, not passed.

## Updater

Pipeline (`pipeline.py`): identify the build (`pe.py`: file version + sha256) → Ghidra export → `program.db`
(`model.py`) → parse sol2 Lua bindings and fingerprints → run key strategies in rounds (keys may depend on keys) →
consensus verdicts (`consensus.py`, `carry.py`) → invariants (`verify.py`) → emit.

- `src/native_updater/spec/*.yaml` defines every key (strategies, invariants, a `live` probe check). The prefix picks
  the mapping section: `Struct.field` → `structs`, `global.x`, `functions.x`, `enums.x`, `container.x.y`,
  `events.ON_X` (native raise sites, `events.py`). Feature areas pair a spec file with a module, e.g. `90-draw.yaml` ↔
  `highlights.py` and `frames.py`, `62-menu-actions.yaml` ↔ `menuops.py`, `66-scripts.yaml` ↔ `scripts.py`,
  `61-menu-edits.yaml` ↔ `menuedits.py`, `72-keyboard.yaml` ↔ `keyboard.py`, `73-components.yaml` ↔ `components.py`,
  `91-visibility.yaml` ↔ `visibility.py`.
- The mapping holds only PROVEN/ANCHORED/INFERRED, non-`internal` keys. Evidence and every Lua binding's handler RVA go
  to `~/.kraken-native/cache/<sha256>/analysis.json`; read it when a value looks wrong.
- Recipes: "Writing a recipe" in `updater/README.md`; explore with `bindings`, `sql` or `Provenance(model).facts(fn)`.
  Name offset params `offset` (YAML reads `off` as `false`).
- `updater/corpus/<version>.golden.json` holds accepted values; update it when a recipe change legitimately moves one.

## API

- No hard-coded offsets: `mapping.Mapping` serves the JSON. `GameSession.attach` picks `mappings/<version>.json` by the
  exe's version resource and requires its `sha256` to match. The `mappingVersions` task writes `mappings/versions.txt`
  (never edit it); a client older than the newest mapping is out of date (`UnsupportedBuildException.outdated`): Kraken
  runs the exe on disk, which only the Jagex Launcher updates. `ClientBuild.version` and the updater's
  `pe.py: file_version` parse versions the same way; change them together. Likewise `Mapping.FORMAT` and
  `emit.py: MAPPING_FORMAT`, the mapping's `format` field: bump both when a mapping from the new updater could mislead
  or break an older client (a key renamed, removed or newly required, a value's meaning or unit, the `events` shape),
  never for a key nothing requires (`docs/developer/mapping-format.md`).
- One RuneLite-shaped layer: concrete classes by domain (`com.kraken.api`, `actor`, `scene`, `collision`, `item`,
  `definition`, `widgets`, `coords`, `events`, `eventbus`, `gameval`). No interfaces or adapters. Use RuneLite's names,
  types and meanings; leave out methods the API can't back (no stubs); put Lua-only reads on the matching class. Lombok
  `@Getter`/`@Setter` for plain fields.
- Plumbing is in `com.kraken.api.internal` (`reader.*`, `event.*`, `ConfigTypes` and its decoders, records like
  `MapCoord`). It and the hooks domain packages share (`Client.getActorReader()`, `toWorld`…) are public only because
  Java has no friend packages; their Javadoc says "Internal".
- Readers resolve offsets in their constructors: `mapping.offset(key)` for required keys (throws
  `MissingMappingException`), `optionalOffset`/`offsetOr`/`has` for keys older mappings lack. Reads use the `safe*`
  helpers and fall back to -1, "", an empty array or null. Chains start at `moduleBase + globals.client`.
- Identity: one handle per actor, pinned to its address (plus an NPC's creation cycle or a player's name), keeping its
  last values once the actor is gone. `TileObject`s are values, `Tile`s read empty once the map base moves, `Widget`s,
  `Projectile`s and `GraphicsObject`s are snapshots.
- Coordinates: actor tiles are scene tiles (`MapCoord`, relative to the map base); `Client.toWorld` gives a
  `WorldPoint`; a `LocalPoint` is scene × 128. The client keeps height in `y` and north in `z`; the API swaps them.
- Read-only, except two kinds of `internal.invoke.NativeCall` the hook DLL runs on the game thread: highlights
  (`com.kraken.api.highlight`, `Client.getHighlights()`; sends diffs, re-applies all on reconnect) and menu actions
  (`com.kraken.api.action.Actions`, `Client.menuAction`; calls the client's own minimenu row bodies and packet
  helpers), with the interaction layer on top (`npc.interact("Attack")`, `Widget.click`/`useOn`, the services
  `Movement`, `Dialogue`, `Inventory`, `Magic`, `Prayers`, `Bank`, `Equipment` in `com.kraken.api.action`; rules,
  click policy and `GONE` checks in `internal.action.Interactions`; results are `ActionResult`s, never exceptions;
  `docs/developer/menu-actions.md`); the menu rules the DLL applies as the client rebuilds the right-click menu (`com.kraken.api.menu`,
  `Client.getMenuEdits()`, `createMenuEntry`, `setMenuEntries`, the `MenuEntry` setters; `docs/developer/menu-edits.md`);
  the visibility rules the DLL applies to every entity each frame (`com.kraken.api.render`,
  `Client.getEntityVisibility()`; `docs/developer/entity-visibility.md`); the draw list the DLL resolves at every
  endFrame and draws at that frame's present (tile areas, paths, lines, sprites and text anchored to NPCs, players
  and world tiles; `com.kraken.api.draw`, `Client.getDrawList()`; `docs/developer/in-game-drawing.md`); and component writes the DLL makes after
  looking the component up by id (the `Widget` text, drag and mouse-repeat setters; text through the client's own
  string assignment and invalidate; `docs/developer/widget-writes.md`).
  Other Lua functions that change the client (camera) are out of scope.
- Events (`com.kraken.api.events`): `EventSource`'s trackers build them, only for subscribed events, by comparing game
  state each time they read. Hook raises (`GameSession.onNative`) decide when they read (the hooked `clientCycle`
  raises once per client cycle; a 250 ms safety read covers dropped raises); ticks always come from the game's
  counters. Where a diff can miss changes (interfaces, varcs), trackers also apply the hook's ordered reports.
  `ScriptPreFired`/`ScriptPostFired` come straight from hook reports (`GameSession.onScript`), with the stacks readable
  via `Client.getIntStack()` and friends during the handler. The bus also matches supertypes and interfaces.
- The `kraken-api-poll` thread is the client thread: every 20 ms, on a raise, or on
  `GameSession.requestFrame` (each game frame while overlays draw in the game; with frame sync the game waits at the
  end of the frame until the overlay is drawn) it runs `invoke*` tasks, events
  (`GameTick` after the tick's other events, `ClientTick` per cycle), `invokeAtTickEnd` tasks, the frame listener
  (overlays), then the 150 ms poll listener.
- Adding a Lua read: take the handler RVA from `analysis.json`, map each constant it uses to a mapping key (adding a
  spec recipe if needed), and replay the steps in the struct's reader (or `Client`), under RuneLite's name if it has
  one. Javadoc names the Lua function and any deliberate divergence.
- Tests: `GameFixture` lays out a fake game in `FakeMemory` at the offsets of the 241.3 test mapping
  (`api/src/test/resources/mappings`, a fixture, not shipped), so tests cover plumbing, not offsets. Extend it for new
  reads. Tests sit in the tested class's package and use `new Client(game.memory, game.map)`. The client module's
  tests can use it too.

## Client

- Guice: `KrakenModule` binds launch-time `@Singleton`s (frame, panels, config, `EventBus`, `PluginManager`), created
  on first use, so request the frame on the EDT after `Theme.install()`. After attaching, `ProcessAttacher` builds the
  session injector (`SessionModule`: `GameSession`, `Client`, `Mapping`, `@Named("pid")`, session services such as
  `callback.ClientThread`; bind new ones there explicitly), then injects the hook (`NativeEventServer.connect()`,
  which waits for the DLL to report every feature) before any attach listener runs. A hook that can't be found,
  injected or connected, or that reports a feature missing, fails the attach (`State.FAILED`): no plugins load. The
  DLL reconnects on its own after a dropped socket and is handed everything again. Pre-game components (frame, dev tools, overlay renderer)
  don't inject session objects; they use `ProcessAttacher`'s state and listeners.
- Mapping order (`ProcessAttacher.resolve`): with `-Dkraken.mappings` only that folder, never the network; else the
  bundled mapping if its `sha256` matches the exe; else `mapping.RemoteMappings.find`, the published one for the exe's
  SHA-256 (signature checked against `PUBLIC_KEYS` before parsing, then `sha256`, `version`, `format`), cached in
  `~/.kraken-native/mappings`, fetched first so corrections land. With none, `UNSUPPORTED` rechecks every 10 minutes on
  the attach thread while the game runs, then attaches (`UNSUPPORTED` → `ATTACHING`). No switch turns downloads or the
  checks off.
- Logging: `java.util.logging` via Lombok `@Log(topic = "kraken")`, shown in the in-app console. `lombok.config` copies
  `@Named` onto generated constructors.
- Plugins (`plugins.Plugin`, `@PluginDescriptor`, `@PluginDependency`): `PluginManager` finds top-level descriptors
  under `com.kraken.client.plugins` (one package each); `SideloadedPlugins` loads those in the jars in
  `~/.kraken-native/sideloaded-plugins`, a parent-first class loader per jar, newest jar first (tests compile their
  jars with `javax.tools`). `PluginManager` gives each plugin a child of the session injector, and starts/stops
  them on the EDT via `@Named("edt")` (tests pass `Runnable::run`). On/off state: config group `kraken`, key =
  `PluginSource.keyName` lower-cased (simple class name for the client's own classes, full name for sideloaded and
  `--plugin` ones; overlay placements likewise). Tests build the session injector from `new GameSession(memory,
  mapping, bus)`.
- Config (`plugins.config`): `ConfigManager.getConfig` proxies a `@ConfigGroup` interface, changes post
  `events.ConfigChanged`, `ui.ConfigPanel` builds the page (supported types listed on `ConfigManager`). Dynamic items:
  `@ShowIf(key, values)` (`ConfigManager.isShown`), `@Suggestions` (filled via `events.ConfigSuggestionsRequested` →
  `suggest`), `Button` (posts `events.ConfigButtonClicked`).
- `KrakenConfig` is the Settings page plus hidden layout state the next launch restores. `FrameRates` tracks game and
  overlay FPS and sets the DLL's unfocused frame cap (`FRAME_LIMIT`).
- Overlays (`ui.overlay`) are for what belongs to the screen (panels): `OverlayRenderer` draws on the poll thread,
  `OverlayCompositor` lays out. Frames go to the DLL's shared-memory `GameSurface`, which the DLL draws inside the
  game's frame; nothing is drawn while the game has no framebuffer (minimized). Alt + drag moves or resizes overlays (`OverlayEditor`), right-click resets;
  `OverlayManager` saves placements in group `overlays`. Frame sync only runs while an overlay at
  `OverlayPosition.DYNAMIC` is added.
- What belongs to the game world (marked tiles, labels and lines on tiles, NPCs and players) goes through a
  `WorldLayer` from the session's `WorldOverlays`: plugins call `layer.set(tileMarks, drawItems)` each `ClientTick`.
  `TileMark`s become the game's own tile highlights (`TileHighlighter`, one `TILE` channel per style), items (and
  tiles that found no channel) go to the draw list. Labels are
  `DrawItem.Text` in `layer.font()`. Don't project world things in an `Overlay.render`: it trails the camera.
  There is no setting for any of this. Worked examples: `plugins.npchighlight` (NPC Indicators), `objectmarkers`,
  `groundmarkers`, `tileindicators`, `actiontester`; `mossgiantkiller` acts through the interaction API and
  services. `tickcounter` is the smallest plugin: it writes the tick count into the chatbox's Report button with
  `Widget.setText`.
- Ported RuneLite plugins (`npchighlight`, `grounditems`, `groundmarkers`, `tileindicators`, `menuentryswapper`,
  `keyremapping`, `entityhider`, `antidrag`) keep RuneLite's config group,
  keys, names and defaults. A setting the client can't back yet stays, marked `@Unsupported("reason")` (greyed out);
  `docs/developer/plugin-ports.md` tracks the gaps and where to wire each one. Shared helpers: `util.*`
  (`WildcardMatcher`, `Text`, `QuantityFormatter`, `ColorUtil`), `game.NpcUtil`, and `ui.Prompts` (text, colour and
  yes/no dialogs where RuneLite uses the chatbox input or its colour picker).
- Keys: the game owns the keyboard. `input.KeyManager` (session service) reads held keys with `GetAsyncKeyState` while
  `Client.isFocused()`, and polls `HotkeyListener`s on the client thread; `Keybind` and `ModifierlessKeybind` settings
  store `keyCode:modifiers`. Remapping and blocking go through the hook's window procedure detour: a table of
  `KeyRemapMode`s and the mode in force (`setRemapTable`, `setRemapMode`), applied in the DLL with no round trip
  (`docs/developer/key-interception.md`). Kraken never sees a key event of its own.
- World Hopper (`worldhopper`): built in, not a plugin. `WorldHopperPanel` is the sidebar's World Hopper tab over
  `WorldService` (the game's `slr.ws` world list); the session's `WorldHopper` hops on game ticks through
  `Client.openWorldHopper`/`hopToWorld` (menu actions) and owns the quick-hop keys; config group `worldhopper`.
- Dev tools: subclass `DevTool<S>` and list it in `DevToolCatalog.create()`. `read(api)` runs on the poll thread and
  returns an immutable snapshot; marks on the scene are draw list items built with `tools.Marks.Builder` and
  returned from `sceneItems(S)` (the DLL places them every frame), marks on
  the screen are painted in `paintOverlay` (with `paintsScreen()` true), which `DevToolManager` draws through an
  `Overlay` of its own on the poll thread; `createView` runs on the EDT.
  Tools read and subscribe only while showing. `PlannedTool` holds spots for features the API can't read yet; `view.GamePicker` lets the user click
  something in the game.

## Reference

- How each part works: `docs/developer/` (start at `architecture.md`; `cookbook.md` has step lists for common changes).
  User guides are in `docs/`. The older design docs (`updater-design`, `event-hooks-design`, `event-backlog`,
  `in-game-drawing`, `menu-actions`, `ghidra-walkthrough`) are in git history: `git show fdc6daf^:docs/<name>.md`.

## Conventions

- No banner comments (`// ---- section ----`); remove any you find.
- Commits never credit AI as a co-author.
- Comments, Javadoc and test messages say what the code does. They never mention RuneLite (credited in the README; the
  generated `gameval` license notices are the exception), don't label extras, and don't call the library "Kraken".
- Javadoc has `@param`/`@return` for every param and return type, and is never a one-liner:

```java
/**
 * This does something
 */
```
