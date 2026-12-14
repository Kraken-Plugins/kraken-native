# Troubleshooting

Most problems show up in two places: the status line on the **Kraken** tab, and the console at the bottom of the
window. When reporting a bug, press **Copy all** in the console and include the log.

## Building

### `No C++ toolchain found to build kraken_hook.dll`

The client build compiles the native hook from C++, and found no compiler. Either:

* install [Visual Studio Build Tools](https://visualstudio.microsoft.com/downloads/) (free) with the **Desktop
  development with C++** workload, then build again; or
* skip the hook build to compile and run the tests (`./gradlew :client:test -x buildNativeHook`). A client built that
  way can't attach, as the game needs the hook (see [The native hook](client.md#the-native-hook)).

A 64-bit MinGW `g++` on `PATH` also works, but builds the hook without its crash guards, so use Visual Studio if you
can.

### `CMake 3.25 or later is needed to build kraken_hook.dll`

Add the **C++ CMake tools for Windows** component in the Visual Studio Installer, or install CMake from
[cmake.org](https://cmake.org/download/) and make sure it's on `PATH`.

### The first build fails offline

The first build downloads Gradle, a JDK 21 if you don't have one, the Java libraries, and MinHook for the native hook.
Run it once with a connection; later builds work offline.

### A `-D` option is ignored or Gradle complains about it

PowerShell splits `-Dname.with.dots=value` at the first dot. Quote it: `"-Dkraken.settings=D:\test.properties"`.

## Launching

### Windows protected your PC

Windows SmartScreen shows this the first time you run the installer or `Kraken.exe`, because they aren't signed and
Windows doesn't know their publisher. Choose **More info**, then **Run anyway**. Check the file against the release's
`SHA256SUMS.txt` first if you like: `Get-FileHash <file>` in PowerShell prints its SHA-256.

### `Could not launch the client, see the console for details`

Kraken couldn't start `osclient.exe`. Usually the game isn't in the Jagex Launcher's default folder: pass its path, as
in `./gradlew :client:run --args="D:/Games/OSRS/osclient.exe"`, or add it to the shortcut's target (see
[Command-line options](client.md#command-line-options)). The console has the exact error.

### The game shows the old login screen

The game needs your Jagex account session to log in, which the Jagex Launcher normally supplies. See
[Logging in with a Jagex account](jagex-accounts.md).

### The game is drawn at the wrong size

The game moves and resizes its own window as it starts, and Kraken puts it back over the game area within a quarter of
a second. If it stays wrong, resize the window or change **Game size** in Settings, and report it with the console's
output.

## Attaching

### `Client 243.1 is out of date: the mappings are for 243.2.`

The game installed on your computer is older than the builds Kraken has mappings for. Kraken starts `osclient.exe`
from the Jagex Launcher's folder as it is and doesn't update it. The Jagex Launcher updates it when you start the
official client from there, so after a game update the file can stay on the old build until you do. This is likely if
you usually play through RuneLite.

1. Close Kraken.
2. In the Jagex Launcher, choose **Old School RuneScape** with the official client as the game client, and press
   **Play**. Let it download the update and start the game, then close the game.
3. Start Kraken again. **Version** under **Game client** on the Kraken tab shows the new build.

If you pass Kraken the path to another copy of `osclient.exe`, update that copy instead.

### `No mapping for client 243.3 yet. Kraken checks every 10 minutes and attaches when one is published.`

The game has updated, and neither Kraken nor the published mappings have one for the new build yet. The game still
runs, but plugins and dev tools have nothing to read until a mapping turns up. A new build is usually mapped and
published within hours. Leave Kraken running: it checks again every 10 minutes and attaches as soon as one is
published, even if you've logged in meanwhile, and the next launch downloads it right away.

If it stays like this long after a game update:

* **Kraken can't download anything.** The console says `Could not download the published mapping for client 243.3
  (build …)` with the reason, such as a timeout or a refused connection. Kraken downloads mappings from
  `raw.githubusercontent.com`; check that a firewall, filter or VPN lets it through. Behind a proxy, give Kraken the
  Java option `-Djava.net.useSystemProxies=true` to use the Windows proxy settings, or `-Dhttps.proxyHost=<host>`
  and `-Dhttps.proxyPort=<port>` ([System Properties](client.md#system-properties) shows where options go). Offline,
  Kraken uses a mapping it downloaded before, but can't get a new one.
* **A downloaded mapping was refused.** The console says `Ignoring the published mapping for client 243.3 (build …)`,
  or `Ignoring the cached mapping …` for the copy Kraken keeps, with the reason. Kraken uses a mapping only if it is
  signed by the project, made from your exact `osclient.exe`, for its version, and in the mapping format this Kraken
  reads; nothing turns the checks off. Just after a mapping is corrected, the download can pair the new file with the
  old signature for a few minutes; Kraken refuses that pair and gets it right on a later check. If it keeps happening,
  the file was damaged or changed on the way: report it as an issue. A refused copy in `~/.kraken-native/mappings` is
  safe to delete.
* **This Kraken is too old for new mappings.** Some game updates change more than a mapping can describe, and when the
  mapping format changes, mappings for new builds are only published in the new format, which an older Kraken never
  sees. Either way the status line stays on this message. Install the newest Kraken release.

If the console says the bundled mapping `was made from a different binary`, your game may instead be an older build
with the same version number: update it through the Jagex Launcher as above. To make a mapping yourself, use the
updater: see [Mapping a new game build](updater.md).

### `No mapping for client 241.4. Run the updater for it.`

This only appears with `kraken.mappings` set: Kraken reads only that folder, never the bundled or published mappings,
and the folder has no `<version>.json` for your game, or has one made from a different `osclient.exe` (the console
says which). Write the mapping there with the updater (see [Mapping a new game build](updater.md)), or start Kraken
without `kraken.mappings`.

### `Could not attach to osclient.exe. See the console.`

Kraken found a mapping but couldn't read the game with it. The console has the reason. If it names a missing mapping
key, the mapping lacks a value Kraken needs: run the updater again and check its summary for what it left out.

### `Could not read the client's build or mapping. See the console.`

Kraken couldn't read `osclient.exe`'s version or the mapping file. Check the path you gave, and if you use
`kraken.mappings`, that the folder holds a readable `<version>.json`.

### The Plugins tab says `No plugins loaded`

Plugins load once Kraken has attached to the game. Wait for the status line to read **Attached**; if it doesn't, see
the messages above.

### A plugin is marked `failed`

Hover over **failed** for the reason, and look in the console for the full error. A plugin that fails to start is
switched off; switch it on again once the cause is fixed.

### A sideloaded plugin isn't listed

Kraken reads `~/.kraken-native/sideloaded-plugins` once it has attached, so restart it after adding a jar. The console
has a line for each jar:

| Console message | What it means |
|---|---|
| `Sideloaded [MyPlugin] from my-plugin.jar` | Loaded; it's in the Plugins tab |
| `Sideloaded jar my-plugin.jar has no plugins` | No public top-level class with `@PluginDescriptor`, or the file isn't a jar |
| `Not loading ... from old.jar: it's loaded from new.jar` | Two jars hold the plugin; the more recently modified one is used. Delete the other while Kraken is closed |
| `Not loading ...: the client has it already` | The class has the same name as one of Kraken's, which always wins. Rename its package |
| `Not loading plugin MyPlugin: it depends on ..., which it can't see` | It depends on a plugin in another jar. Put both in one jar |
| `Can't load ... from my-plugin.jar` | The class doesn't link, usually because the jar was built against another version of Kraken or needs a library it doesn't include |

## The Native Hook

Kraken needs its native hook to attach. If it can't be injected, the console shows `Could not inject the native hook
into osclient.exe` as an error, the status line reads `Could not inject the native hook. See the console.`, and
plugins don't start. The line below it says why:

| Console message | What it means |
|---|---|
| `kraken.hook.dll names <path>, which doesn't exist` | The `kraken.hook.dll` property points at a missing file. Fix the path or remove the property |
| `kraken_hook.dll isn't on the classpath; build and bundle it with ./gradlew :client:buildNativeHook` | The client was built with `-x buildNativeHook`. Build with a C++ toolchain to include the DLL |
| `Could not extract kraken_hook.dll from the classpath` | Kraken couldn't copy the DLL to a temporary file. Check that `%TEMP%` is writable |
| `Could not listen for the native hook on a loopback port` | Windows had no free loopback port to give. Restart Kraken; if it keeps happening, check what holds the ports (`netstat -ano`) |
| `CreateFileMapping Local\KrakenHookPort-<pid> failed` | Kraken couldn't publish its port for the game. Restart Kraken and the game |
| `kraken_hook.dll didn't connect within 15 seconds of being injected` | The game loaded the DLL but it never reported back. Security software that blocks loading code into other processes can cause this |
| `Mapping <version> has no raise site for <NAME>`, or a missing `functions.<name>` | The game's mapping lacks a function the hook needs. Re-run the updater |
| `kraken_hook.dll installed <n> of <m> requested hooks for client <version>` | The hook couldn't install on some of the game's functions, usually because the mapping points at the wrong place. Re-run the updater |
| `kraken_hook.dll couldn't set up <features>: mapping <version> lacks what they need` | The game's mapping is missing what those features need. Re-run the updater |

While the game is running, `Native event hook disconnected; it connects again within a second.` means the connection
dropped. The hook reconnects on its own. Menu actions and widget writes are dropped meanwhile, and highlights, menu
rules, visibility rules and drawings are sent again once it's back.

## Settings

### Starting over

Close every Kraken and delete `~/.kraken-native/settings.properties` to reset every setting, plugin switch and overlay
position. Dev tool choices are kept separately, in the Windows registry under
`HKEY_CURRENT_USER\Software\JavaSoft\Prefs\com\kraken\client\ui\devtools`.
