# Example Plugin

A plugin project of its own, outside the Kraken checkout, set up for building and trying plugins in Kraken. To start
a plugin, copy this folder, and copy `gradlew`, `gradlew.bat` and `gradle/wrapper` from the root of this repo into it
(or run `gradle wrapper` there). Running the plugin needs Windows and the game installed by the Jagex Launcher. Gradle
downloads JDK 21 if it isn't installed.

The plugin, **Example**, counts game ticks, shows the count and your world tile in a panel, and marks the tile you're
standing on. It has the parts most plugins have: settings, event handlers, an overlay and a mark on the scene.

| File | What it's for |
|---|---|
| `settings.gradle` | Names the project, lets Gradle download JDK 21, and holds the switch for building against a checkout of Kraken |
| `gradle.properties` | `krakenVersion`, the Kraken release to compile against and run |
| `build.gradle` | The dependencies, `runKraken` and `sideload` |
| `src/main/java` | The plugin: `ExamplePlugin`, its settings `ExampleConfig` and its panel `ExampleOverlay` |
| `src/launcher/java` | `ExamplePluginLauncher`, a `main` that starts Kraken with the plugin loaded |

## Running It

```powershell
./gradlew runKraken
```

`runKraken` starts Kraken and the game with the plugin loaded straight from the build, next to the built-in plugins.
Kraken comes from Kraken's Maven repository, `https://repo.kraken-plugins.com`, in the version `gradle.properties`
names, so nothing needs to be installed and the plugin runs in the Kraken it was compiled against. The plugin starts
on its own, because it doesn't set `enabledByDefault = false`; switch it off and on in the **Plugins** tab.

* Gradle looks for a newer `latest.release` once a day; `--refresh-dependencies` looks now.
* `--debug-jvm` waits for a debugger on port 5005 before starting.
* `--args` replaces Kraken's command line, which is `--developer-mode` here. A game that isn't in the Jagex Launcher's
  folder goes at its end: `--args="--developer-mode D:\Games\osclient.exe"`.
* `-Dkraken.<option>=<value>` is handed on to Kraken, for instance `-Dkraken.settings=build/settings.properties` to
  keep the plugin's settings apart from the installed Kraken's.

In an IDE, run or debug `ExamplePluginLauncher` as you would any `main`, with `--developer-mode` as its program
arguments. A debugger can then swap in edited method bodies while the game keeps running.

From this repo, use the repo's wrapper with `-p`:

```powershell
./gradlew -p examples/example-plugin runKraken
```

## Trying It in the Installed Kraken

```powershell
./gradlew sideload
```

`sideload` builds the jar and copies it to `~/.kraken-native/sideloaded-plugins`, where the installed Kraken loads
plugins from when it attaches to the game. Close Kraken first: it keeps the jars it loaded open, so Windows won't let
the copy replace one. Set `krakenVersion` to the version the installed Kraken shows in the Version row of its Kraken
tab, so the plugin compiles against what it will run in. [Sideloading a jar](../../docs/writing-plugins.md#sideloading-a-jar)
says how the folder is loaded.

## Building Against a Checkout

To try the plugin with changes to Kraken that aren't released yet, uncomment the `includeBuild` block in
`settings.gradle` and point it at the checkout. Gradle then compiles the plugin against the checkout's `api` and
`client` and runs that Kraken, rebuilding it as it changes. Running it builds `kraken_hook.dll`, which needs a C++
compiler (see `client/src/main/native/kraken_hook/README.md`).

## Making It Yours

1. Rename the package `com.example` and the classes, and change `group`, `version` and `rootProject.name`.
2. Point `mainClass` in `runKraken` at your launcher.
3. Give the settings group (`ExampleConfig.GROUP`) a name no other plugin uses.

A library the plugin needs that Kraken doesn't have goes inside the plugin's jar, since each sideloaded jar only sees
Kraken and its own classes. [Writing a plugin](../../docs/writing-plugins.md) covers the rest: settings, overlays,
drawing on the scene, keys and acting on the game.
