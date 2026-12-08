# Writing a Plugin

A Kraken plugin has the same shape as a RuneLite plugin: a `Plugin` subclass with a `@PluginDescriptor`, injected
services, `startUp` and `shutDown`, `@Subscribe` methods for game events, a settings interface and overlays. This page
walks through one, then covers each part. The [API guide](api.md) covers what you can read from the game.

## Where Plugins Live

The simplest place is a package of its own under `client/src/main/java/com/kraken/client/plugins/`, like the built-in
plugins. Kraken finds every class with a `@PluginDescriptor` there when it starts, so there's nothing to register.

A plugin class elsewhere on the classpath can be loaded with `--plugin`:

```powershell
./gradlew :client:run --args="--plugin com.example.MyPlugin"
```

Or start Kraken from a `main` of your own, with your plugins added to the built-in ones:

```java
public static void main(String[] args) throws Exception {
    KrakenClient.launch(args, MyPlugin.class);
}
```

### Sideloading a Jar

Kraken also loads the plugins in every jar in `~/.kraken-native/sideloaded-plugins`, a folder it creates the first time
it attaches to the game. This works in the installed app too, with no options. The folder is read once Kraken has
attached, so restart Kraken to load a new jar.

A plugin to sideload is a Gradle project of its own, with no checkout of Kraken needed. It compiles against the client
from Kraken's Maven repository, `https://repo.kraken-plugins.com`, which needs no account or token. The client brings
the API and Guice with it, and `compileOnly` keeps all three out of your jar, since Kraken has them when the plugin
runs:

```groovy
plugins {
    id 'java'
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
    maven { url = 'https://repo.kraken-plugins.com' }
}

dependencies {
    // The version of Kraken the plugin will run in: the Version row of the Kraken tab, or the release's name
    compileOnly 'com.github.kraken:kraken-native-client:0.1.5'
}
```

`./gradlew jar` writes the jar to `build/libs`; copy it into the folder. Lombok works as in any project: add
`compileOnly` and `annotationProcessor` lines for `org.projectlombok:lombok`.

[`examples/example-plugin`](../examples/example-plugin/README.md) is such a project, ready to copy. Besides building
the jar, its `runKraken` task starts Kraken and the game with the plugin loaded straight from the build, in the Kraken
version it compiles against, and its `sideload` task copies the jar into the folder.

To build against a checkout of Kraken instead, such as a change that isn't released yet, run
`./gradlew publishToMavenLocal` in the checkout (add `-x buildNativeHook` without a C++ compiler), add `mavenLocal()` to
the plugin's `repositories`, and use the checkout's version with `-SNAPSHOT`, such as `0.1.0-SNAPSHOT` for a
`version.txt` of `0.1.0`.

How the folder is loaded:

* A plugin is any public top-level class in a jar with a `@PluginDescriptor`, in any package.
* Each jar has a class loader of its own. Its classes see Kraken, the API, Kraken's libraries and the jar's other
  classes, but no other jar's. Put any other library your plugin needs inside its jar (a fat jar). A plugin can depend
  on a built-in plugin or on one in its own jar, but not on one in another jar.
* A class Kraken has already always comes from Kraken, so a jar can't replace a built-in plugin or one of Kraken's
  libraries.
* When two jars hold the same plugin class, it's loaded from the jar modified most recently, so a new build dropped
  next to an old one wins.
* Kraken keeps a jar open while it runs, so Windows won't let you replace or delete it until Kraken is closed.
* In the Plugins tab a sideloaded plugin has an orange box after its name; hover over it for the jar's name.
* Its on/off state and its overlays' places are saved under its full class name, such as
  `kraken.com.example.myplugin`, so they never mix with a built-in plugin's of the same simple name. The full name
  stays the same if you later run the plugin with `--plugin` instead.
* Build against the version of Kraken that will run the jar. The installed app carries only the parts of Java that
  Kraken uses itself, so a plugin that needs another Java module fails to load there.

The console says what was loaded from each jar, and why anything was skipped.

## A First Plugin

The Tick Counter plugin (`plugins/tickcounter`) is the smallest complete example. It counts game ticks, shows the count
on the chatbox's Report button in place of the word "Report", and logs it. It has two parts.

### Settings

An interface extending `Config`, with a `@ConfigGroup` naming where its values are kept. Each `@ConfigItem` method's
`default` body is the default value. The settings page is built from it.

```java
@ConfigGroup("tickcounter")
public interface TickCounterConfig extends Config {

    @Range(max = 60)
    @Units(Units.MINUTES)
    @ConfigItem(keyName = "logInterval", name = "Log every",
            description = "How often to log the count to the console. 0 never logs it.", position = 0)
    default int logInterval() {
        return 1;
    }
}
```

### The Plugin

```java
@Log(topic = "kraken")
@PluginDescriptor(
        name = "Tick Counter",
        description = "Counts game ticks while you're logged in and shows the count on the Report button",
        tags = {"tick", "timer", "report", "example"},
        enabledByDefault = false
)
public class TickCounterPlugin extends Plugin {

    private static final int TICKS_PER_MINUTE = 100;

    static final String REPORT = "Report";

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private TickCounterConfig config;

    private int ticks;

    @Provides
    TickCounterConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(TickCounterConfig.class);
    }

    @Override
    protected void startUp() {
        clientThread.invoke(() -> ticks = 0);
    }

    @Override
    protected void shutDown() {
        clientThread.invoke(() -> setReportText(REPORT));
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        if (event.getGameState() == GameState.LOGIN_SCREEN || event.getGameState() == GameState.HOPPING) {
            ticks = 0;
        }
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        ticks++;
        setReportText(String.valueOf(ticks));
        int every = config.logInterval() * TICKS_PER_MINUTE;
        if (every > 0 && ticks % every == 0) {
            log.info("Tick counter: " + ticks + " ticks");
        }
    }

    private void setReportText(String text) {
        Widget report = client.getWidget(InterfaceID.Chatbox.REPORTABUSE_TEXT1);
        if (report != null) {
            report.setText(text);
        }
    }
}
```

* The `@Provides` method is what lets you `@Inject` the config. Without it the plugin fails to load.
* `startUp` and `shutDown` run on the Swing thread. The event handlers run on the client thread, so the plugin resets
  the count and puts the button's text back through `clientThread.invoke`, which keeps `ticks` and the widget writes on
  one thread.
* Kraken registers the `@Subscribe` methods after `startUp` returns, and unregisters them before `shutDown`.
* `Widget.setText` changes the game's own interface through the [native hook](client.md#the-native-hook), from the
  next frame. The game keeps the text until its own scripts or a reload of the chatbox set it again, so the plugin sets
  it every tick and puts "Report" back when it stops. [Widget writes](api.md#widget-writes) lists the other setters.
* A plugin that draws its own panel or outlines adds [overlays](#overlays) in `startUp` and removes them in `shutDown`.

### Running It

Start Kraken, open the **Plugins** tab and switch the plugin on. Plugins load once Kraken has attached to the game, so
they only appear then. Your plugin's on/off state, and its settings, are saved in
`~/.kraken-native/settings.properties`. Use `"-Dkraken.settings=<file>"` to keep a separate file while you develop.

## The Descriptor

| Attribute | Default | What it does |
|---|---|---|
| `name` | Required | The name in the Plugins tab |
| `description` | `""` | Shown when hovering over the plugin |
| `tags` | None | Extra words the Plugins search matches |
| `enabledByDefault` | `true` | Whether the plugin is on before the user has switched it |
| `conflicts` | None | Names of plugins that can't run alongside this one. Switching this on offers to switch them off |
| `hidden` | `false` | Leaves the plugin out of the Plugins tab. It still loads and starts by its saved setting |
| `developerPlugin` | `false` | Loads the plugin only with `--developer-mode` |

## What You Can Inject

| Type | What it is |
|---|---|
| `Client` | The game. See the [API guide](api.md) |
| `Movement`, `Dialogue`, `Inventory`, `Magic`, `Prayers`, `Bank`, `Equipment` | The services that act on the game by id or name; see [Interacting](api.md#interacting) |
| `ClientThread` | Runs code on the client thread: `invoke`, `invokeLater`, `invokeAtTickEnd` |
| `EventBus` | The bus events are posted on, for posting your own or subscribing other objects |
| `ConfigManager` | Reads and writes settings: `getConfig`, `getConfiguration`, `setConfiguration` |
| `OverlayManager` | Adds and removes overlays |
| `GameSession` | The attached game session |
| `KeyManager` | Which keys are held while the game has the keyboard; see [Keys](#keys) |
| `ScheduledExecutorService` | A shared background scheduler, for work that shouldn't hold up the client thread |
| Your plugin, config and overlays | Each plugin has its own injector, so its classes can inject each other |

## Settings

| Annotation | Goes on | What it does |
|---|---|---|
| `@ConfigGroup("name")` | The interface | Where the values are kept, as `name.key` |
| `@ConfigItem` | A method | One setting: `keyName`, `name`, `description`, and optionally `position`, `section`, `hidden`, `secret` (masks text) and `warning` (asks before a change) |
| `@ConfigSection` | A `String` field | A collapsible group: `name`, `description`, `position`, `closedByDefault`. Items join it with `section = <the field>` |
| `@Range(min, max)` | A number | Bounds the spinner |
| `@Units(Units.PIXELS)` | A number | A suffix such as `px`, `ms`, ` ticks` or `fps` |
| `@Alpha` | A `Color` | Lets the colour picker set transparency |
| `@ShowIf(key, values)` | An item or section | Shows it only while another item has one of the values |
| `@Suggestions` | A `String` | Adds a drop-down your plugin fills when it opens |
| `@Unsupported("reason")` | An item | Greys it out, with a tooltip saying it's currently unsupported and why. For a setting your plugin can't act on yet |

Supported types are `boolean`, `int`, `long`, `float`, `double`, `String`, enums, `Set`s of an enum, `Color`,
`Dimension`, `Point`, `Rectangle` (no control, so for hidden items), `Keybind` and `Button`.

A `void` method with the same `keyName` and one parameter is a setter. Changes post `ConfigChanged`, usually on the
Swing thread; check `event.getGroup()` and hand any game work to the client thread.

### Buttons, Drop-Downs and Conditional Items

The Action Tester plugin uses all three; shortened from `ActionTesterConfig`:

```java
@ShowIf(key = "test", values = {"MOUSE_CLICK"})
@ConfigItem(keyName = "clickPoint", name = "Click at", description = "The canvas point to click, x then y.",
        position = 18)
default Point clickPoint() {
    return new Point(400, 300);
}

@Suggestions
@ConfigItem(keyName = "npc", name = "NPC", description = "The NPC to act on, by name.", position = 5)
default String npc() {
    return "";
}

@ConfigItem(keyName = "run", name = "Run", description = "Run the action once now.", position = 30)
Button run();
```

A button posts `ConfigButtonClicked` when pressed, and a suggestions drop-down posts `ConfigSuggestionsRequested`
each time it opens. Answer with `suggest`, from any thread:

```java
@Subscribe
public void onConfigButtonClicked(ConfigButtonClicked event) {
    if (MyConfig.GROUP.equals(event.getGroup()) && "run".equals(event.getKey())) {
        clientThread.invoke(this::run);
    }
}

@Subscribe
public void onConfigSuggestionsRequested(ConfigSuggestionsRequested event) {
    if (MyConfig.GROUP.equals(event.getGroup()) && "npc".equals(event.getKey())) {
        clientThread.invoke(() -> event.suggest(client.getNpcs().stream().map(NPC::getName).distinct().toList()));
    }
}
```

## Keys

The game takes the keyboard, so Kraken never gets its key events. `KeyManager` reads which keys are held instead, while
the game has the keyboard. It can't stop the game from seeing a key, so a hotkey should be one the game doesn't use.

Give the user a `Keybind` setting and listen for it with a `HotkeyListener`; both methods run on the client thread:

```java
@ConfigItem(keyName = "hotkey", name = "Hotkey", description = "Hold to show everything")
default Keybind hotkey() {
    return Keybind.ALT;
}
```

```java
private final HotkeyListener hotkeyListener = new HotkeyListener(() -> config.hotkey()) {
    @Override
    public void hotkeyPressed() {
        showAll = true;
    }

    @Override
    public void hotkeyReleased() {
        showAll = false;
    }
};

@Override
protected void startUp() {
    keyManager.registerHotkeyListener(hotkeyListener);
}

@Override
protected void shutDown() {
    keyManager.unregisterHotkeyListener(hotkeyListener);
}
```

`keyManager.isKeyPressed(KeyEvent.VK_SHIFT)` reads one key now, from any thread.

## Events and the Client Thread

Any public or private method annotated `@Subscribe` that takes one event is a handler. [Events](events.md) lists them
all. Game events arrive on the client thread; settings events (`ConfigChanged`, `ConfigButtonClicked`,
`ConfigSuggestionsRequested`) arrive on the Swing thread.

Keep a plugin's game state on the client thread, in handlers, `clientThread.invoke` tasks and overlay `render`
methods, and it needs no locking.

Spawn events only report what appears after tracking starts. A plugin switched on mid-game doesn't get spawns for what
was already there, so read it when it starts, for example:

```java
@Override
protected void startUp() {
    clientThread.invoke(this::rebuild);
}

private void rebuild() {
    highlighted.clear();
    for (NPC npc : client.getNpcs()) {
        if (matches(npc)) {
            highlighted.add(npc);
        }
    }
}
```

Clear what you track on `GameStateChanged` with `GameState.LOADING`: a map load posts spawns for the new area but no
despawns for the old one.

## Acting on the Game

Subjects act by the option text the player sees, and the services find what to act on by id or name. One action per
tick is plenty; the game runs each at the start of its next frame:

```java
@Inject
private Client client;

@Inject
private Inventory inventory;

@Subscribe
public void onGameTick(GameTick event) {
    Player me = client.getLocalPlayer();
    if (me == null || me.isInteracting() || inventory.isFull()) {
        return;
    }
    client.getScene().getTileObjects().stream()
            .filter(o -> "Oak".equals(o.getName()))
            .min(Comparator.comparingInt(o -> o.getWorldLocation().distanceTo(me.getWorldLocation())))
            .ifPresent(oak -> {
                ActionResult result = oak.interact("Chop down");
                if (!result.isSent()) {
                    log.fine("Couldn't chop: " + result);
                }
            });
}
```

Every call returns an `ActionResult` instead of throwing: `SENT`, or why nothing was sent. [Interacting](api.md#interacting)
lists the methods, the results and the mouse click setting.

## Overlays

Overlays are for what belongs to the screen: a panel, a counter, a readout. What belongs to a place in the game
world, such as a marked tile or a label over an NPC, goes to a world layer instead
([drawing on the scene](#drawing-on-the-scene)), which keeps it on the scene while the camera moves.

Extend `Overlay` and override `render(Graphics2D)`, or extend `OverlayPanel` for a panel of lines. Coordinates are game
canvas pixels. `render` runs on the client thread, once per game frame, up to the overlay frame rate set in Settings. Overlays are not added
for you: inject yours into the plugin, add it with `overlayManager.add(overlay)` in `startUp` and remove it with
`overlayManager.remove(overlay)` in `shutDown`.

An `OverlayPanel` is a panel of lines that the user can move and resize. Fill `panelComponent` each frame and return
`super.render(graphics)`; return `null` to draw nothing. A panel showing a plugin's count:

```java
class CountOverlay extends OverlayPanel {

    private final CountPlugin plugin;
    private final Client client;

    @Inject
    CountOverlay(CountPlugin plugin, Client client) {
        super(plugin);
        this.plugin = plugin;
        this.client = client;
        setPosition(OverlayPosition.TOP_LEFT);
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        if (!client.isLoggedIn()) {
            return null;
        }
        panelComponent.getChildren().add(TitleComponent.builder().text("Count").color(Theme.ACCENT).build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Ticks:").right(String.valueOf(plugin.getTicks())).build());
        return super.render(graphics);
    }
}
```

| Setting | Values |
|---|---|
| `setPosition` | `TOP_LEFT` (default), `TOP_CENTER`, `TOP_RIGHT`, `BOTTOM_LEFT`, `BOTTOM_RIGHT`, `CANVAS_TOP_RIGHT`, or `DYNAMIC` for drawing anywhere, such as on things in the scene |
| `setLayer` | `ABOVE_SCENE`, `UNDER_WIDGETS` (default), `ABOVE_WIDGETS`, `ALWAYS_ON_TOP`. Every layer draws over the game's interfaces; layers only order overlays among themselves |
| `setPriority` | `Overlay.PRIORITY_LOW` to `PRIORITY_HIGHEST`. Higher sits nearer its corner, or on top for `DYNAMIC` |
| `setMovable`, `setResizable` | Whether Alt-drag can move or resize it. Panels are both |

Each overlay's placement is saved under its class name, so give your overlays distinct names. For a plugin that doesn't
come with Kraken (sideloaded, or given with `--plugin`), that's the full class name, package included.

An overlay at `DYNAMIC` can also draw on things in the scene by projecting them to the canvas
(`npc.getCanvasTilePoly()`, `Perspective.localToCanvas(client, localPoint, plane)`, `OverlayUtil.renderPolygon`).
It places them from a read of the game made after the frame was built, so they trail a moving camera, and with
**Keep in step with the game** on the game waits at the end of each frame while `render` runs. Use it for shapes a
world layer can't draw.

## Drawing on the Scene

Inject `WorldOverlays`, take a `WorldLayer` in `startUp`, hand it everything to draw on each `ClientTick`, and close
it in `shutDown`. The layer keeps what you gave it on the scene until you give it something else:

```java
@Inject
private Client client;

@Inject
private WorldOverlays worldOverlays;

private volatile WorldLayer layer;

@Override
protected void startUp() {
    layer = worldOverlays.createLayer();
}

@Override
protected void shutDown() {
    layer.close();
    layer = null;
}

@Subscribe
public void onClientTick(ClientTick event) {
    WorldLayer layer = this.layer;
    if (layer == null) {
        return;
    }
    Player me = client.getLocalPlayer();
    if (me == null || me.getWorldLocation() == null) {
        layer.clear();
        return;
    }
    List<DrawItem> items = new ArrayList<>();
    for (NPC npc : client.getNpcs()) {
        Anchor at = Anchor.npc(npc);
        items.add(new DrawItem.TileArea(at, npc.getFootprintSize(), npc.getFootprintSize(), Color.CYAN, null, 2));
        items.add(DrawItem.Text.label(at.lift(240), npc.getName(), layer.font(), Color.CYAN));
    }
    layer.set(List.of(new TileMark(me.getWorldLocation(), Color.YELLOW, new Color(255, 255, 0, 40), 2)), items);
}
```

A layer takes two kinds of thing:

* `TileMark`: one world tile with an outline and a fill. The game draws it as one of its own tile highlights where it
  can (inside the scene, under the interface), and it is drawn like an item otherwise, as when the game has no
  highlight channel left for it.
* Draw list items ([draw list](api.md#draw-list)): tile areas, paths, lines, sprites and text, each tied to an NPC, a
  player or a world tile by an `Anchor`. The native hook places them in every frame of the game.

`set` works out anew each time how things are drawn, so calling it every client tick is all a plugin has to do.
Setting the same things again costs nothing. Nothing is drawn while the game isn't logged in. Build anchors from handles you already hold (`Anchor.npc(npc)`, `Anchor.tile(worldPoint)`)
rather than reading positions: the hook finds the position itself, every frame. The Tile Indicators plugin is a short
example, and NPC Indicators a longer one.

For outlines around models (NPCs, objects, items), [highlights](api.md#highlights) look better: the game draws them
itself, around the model, following the camera.

## Logging

Log through `java.util.logging`, for example with Lombok's `@Log(topic = "kraken")`. Messages at `INFO` and above
appear in Kraken's console.

## When Things Go Wrong

* If `startUp` throws, Kraken logs it, runs `shutDown`, marks the plugin **failed** in the Plugins tab and switches it
  off.
* If the plugin can't be built, for instance an `@Inject` of a config without a `@Provides`, it's listed as **failed**
  and can't be switched on.
* If a handler throws, the exception is logged and the other handlers still run.

## Depending on Another Plugin

`@PluginDependency(OtherPlugin.class)` loads and starts the other plugin first, and gives yours the services it shares.
The other plugin shares them by overriding `getPublicModule()` to return a Guice module. If it returns `null`, plugins
that depend on it fail to load.

## Coming From RuneLite

Most of RuneLite's plugin API carries over, under `com.kraken` package names. The differences you're likely to meet:

| RuneLite | Kraken |
|---|---|
| `net.runelite.api.*`, `net.runelite.client.*` | `com.kraken.api.*` for the game, `com.kraken.client.*` for plugins, settings and overlays |
| `net.runelite.client.eventbus.Subscribe` | `com.kraken.api.eventbus.Subscribe` |
| `clientThread.invoke(() -> value)` returning a value | Only `Runnable` and `BooleanSupplier` tasks |
| `client.menuAction(...)` | `client.getActions()`, which reports whether it sent |
| `@ConfigItem(hidden = ...)` with `hide`/`unhide` | `@ShowIf` |
| Keybind settings and `KeyManager` | `Keybind` settings and `KeyManager` work, but Kraken only sees which keys are held: register a `HotkeyListener`, not a `KeyListener`, and a key can't be consumed or remapped |
| Adding menu entries, consuming clicks | Not supported: Kraken can't change the game's menu |
| A setting the client can't back | Keep it and mark it `@Unsupported("reason")`; the settings page greys it out |
| `ItemManager`, `SpriteManager`, info boxes, `Notifier`, `ClientToolbar` | Not available yet |
| Minimap and clickbox helpers, actor hulls | Not available yet |
| Plugin on/off key | `kraken.<class name in lower case>`, such as `kraken.tickcounterplugin` for a built-in plugin. A sideloaded or `--plugin` plugin uses its full class name, such as `kraken.com.example.myplugin` |
