# Releasing

How the Build workflow tests and packages Kraken, and how to publish a release that players download and run without
Java, Gradle or a checkout.

## What the Workflow Does

[`.github/workflows/build.yml`](../../.github/workflows/build.yml) runs on every push to `master`, every pull request,
and on demand (**Actions** > **Build** > **Run workflow**). It has three jobs:

1. **Pick the version** works out the version from [`version.txt`](../../version.txt) and the release tags (see
   [Versions](#versions)).
2. **Test and package** runs on a Windows runner, which has Visual Studio's C++ tools, CMake and WiX Toolset 3, with
   Temurin 21. `gradlew.bat build` runs the API's and the client's tests and builds `kraken_hook.dll` with the `msvc`
   preset, which the client jar carries. `:client:packageRelease` then packages the app (see [Packaging](#packaging))
   into `client/build/release/`, and those files are uploaded as the run's artifact, `kraken-<version>-windows-x64`,
   kept for 14 days. Download it from the run's summary page to try a pull request's build. It also stages the API and
   client jars for the [Maven repository](#the-maven-repository) as a second artifact, `kraken-<version>-maven`. If a
   test fails, the test reports are uploaded as `test-reports` instead.
3. **Publish the release** runs only for `master`, and only once the build has passed, so a release always carries
   files that passed the tests. On Linux, it downloads the files, writes `SHA256SUMS.txt`, writes the release notes
   (also shown on the run's summary page) and publishes the GitHub release, which tags the built commit
   `v<version>`. Then it [publishes the mappings](#publishing-the-mappings) for installed clients, and the jars to the
   [Maven repository](#the-maven-repository).

## What a Release Holds

| File | What it is |
|---|---|
| `Kraken-<version>-windows-x64-setup.exe` | Installs Kraken for the current Windows user, in `%LOCALAPPDATA%\Kraken` unless they pick another folder, with a Start menu shortcut and, if they want, a desktop one. Needs no administrator rights. A newer installer replaces the installed version |
| `Kraken-<version>-windows-x64.zip` | The same app without installing: unzip it anywhere and run `Kraken\Kraken.exe` |
| `kraken-api-<version>.jar` | The API on its own |
| `SHA256SUMS.txt` | The SHA-256 checksum of each file |

[`.github/scripts/release-notes.sh`](../../.github/scripts/release-notes.sh) writes the notes: how to install Kraken
and get started, links to the user guides at the release's tag, the game versions the bundled mappings cover, the
commits since the previous release tag, and where plugin developers start: the release's Maven coordinates and
[`examples/example-plugin`](../../examples/example-plugin/README.md) at the release's tag. Commits are grouped by their [conventional commit](https://www.conventionalcommits.org/)
type: `feat` under Features, `fix` and `perf` under Fixes, everything else (including commits with no type) under
Other Changes, with the scope in bold and a `!` breaking change marked **Breaking:**. Merge commits are left out; the commits they bring in are listed. Edit the notes
on the release page afterwards if needed.

## The Maven Repository

Each release also publishes the API and the client to Kraken's Maven repository, `https://repo.kraken-plugins.com`, so
plugins and tools compile against them without a checkout or a token
([Sideloading a jar](../writing-plugins.md#sideloading-a-jar) shows a plugin's build):

| Artifact | What it is |
|---|---|
| `com.github.kraken:kraken-native-api:<version>` | The API, with the bundled mappings. Brings JNA and Gson at run time |
| `com.github.kraken:kraken-native-client:<version>` | The client, with `kraken_hook.dll`. Brings the API and Guice at compile time, so a plugin needs only this one `compileOnly` dependency |

Each comes with its POM, Gradle module metadata and a sources jar.
[`gradle/publishing.gradle`](../../gradle/publishing.gradle), which both projects apply, sets this up. The client applies
`java-library` beside `application` so that the API and Guice, whose types plugins use, are `api` dependencies.

* `./gradlew publishAllPublicationsToStagingRepository` writes the repository layout to `build/maven-repo`. The **Test
  and package** job runs it on every build, so pull requests check the publishing too, and uploads the folder as the
  `kraken-<version>-maven` artifact. Only that Windows job can build the DLL the client jar carries.
* **Publish the release** copies the folder into the S3 bucket behind the repository,
  `s3://kraken-bootstrap-static/maven/`, with the AWS CLI. It runs after the GitHub release, so players get a release
  even while the repository's storage is unreachable; re-run the job to publish the jars then. It needs three
  repository secrets, the same ones kraken-api's release uses: `SEAWEED_ACCESS_KEY`, `SEAWEED_SECRET_KEY` and
  `SEAWEED_URL` (the S3 endpoint).
* The staged `maven-metadata.xml` lists only the version being released and replaces the bucket's. Older versions'
  files stay, so a build that names an exact older version still resolves. A version range only ever sees the newest
  release: `0.1.+` stops resolving once the newest is 0.2.0, so plugins should name an exact version.
* `./gradlew publishToMavenLocal` puts the same artifacts in `~/.m2` as `<version.txt>-SNAPSHOT`, for building a plugin
  against a checkout.

## Publishing the Mappings

**Publish the release** also signs every bundled mapping and commits it to the `published-mappings` branch, where an
installed Kraken downloads the mapping for a game build it doesn't bundle
([mapping-format.md](mapping-format.md#published-mappings)). So merging a mapping pull request reaches every installed
Kraken from the release that added the download, without a new install, as long as the build needs no code change.

[`.github/scripts/publish-mappings.sh`](../../.github/scripts/publish-mappings.sh) runs after the GitHub release, so
the release is out even if publishing fails, and before the Maven upload, so an unreachable homelab doesn't stop it:

1. It publishes only from the newest commit of `master` (`BRANCH` overrides it). Re-running an older release's job
   prints a notice and publishes nothing, so it never puts back a mapping a newer commit corrected.
2. Without the `MAPPINGS_SIGNING_KEY` secret it fails with `::error::`. Add the secret and re-run the job.
3. It writes the key to a temporary file only it can read, removed on exit, and refuses a key whose public half isn't
   in `RemoteMappings.PUBLIC_KEYS` (it reads them from the Java source), so a wrong secret fails here instead of in
   every client.
4. It checks out `published-mappings` in a worktree, or starts it as an orphan branch with a README if it doesn't
   exist yet. Every git command that touches the worktree runs with `core.autocrlf=false`, since the signatures cover
   exact bytes.
5. For each `api/src/main/resources/mappings/*.json` it reads `format` and `sha256` with `jq` (a file without `format`
   is skipped with a warning) and copies the file to `v<format>/<sha256>.json` when that is missing or different. Each
   copied file is signed with `openssl pkeyutl -sign -rawin`, and the new signature is verified before anything is
   committed. An unchanged file is signed again only if its signature doesn't verify with the current key.
6. It commits as `github-actions[bot]` with `chore(mappings): publish <version> (<first 12 of sha256>)` and pushes the
   commit from the main checkout with the job's `GITHUB_TOKEN`, which starts no workflow run. Nothing changed means no
   commit.

A failure here fails the job, but the Maven upload after it still runs as long as the GitHub release was published:
those steps check the `Publish` step's outcome rather than the job's.

Files are never deleted, so a build stays published after a newer one replaces it in `master`. Pull request builds
never publish, since the job runs only for `master`.

`publish-mappings.sh --dry-run` prints what it would copy, sign and push, pushes nothing, and signs only if
`MAPPINGS_SIGNING_KEY` is set. Run it in a scratch clone: it adds a worktree to the repository it runs in, and removes it
on exit.

### The Mapping Signing Key

The key is an Ed25519 key pair, in the same formats as the Kraken Gradle plugin's repository keys, kept apart from
them. Make it outside the repository:

```bash
openssl genpkey -algorithm ed25519 -out mappings-signing.pem
openssl pkey -in mappings-signing.pem -pubout -outform DER | base64 -w0   # the public key line for the client
gh secret set MAPPINGS_SIGNING_KEY --repo Kraken-Plugins/kraken-native < mappings-signing.pem
```

The public key line goes in `RemoteMappings.PUBLIC_KEYS`. It's public, and safe to commit. The private key is only the
repository secret and wherever its owner keeps secrets.

To rotate it:

1. Add the new public key to `PUBLIC_KEYS` beside the old one, and release.
2. Switch the `MAPPINGS_SIGNING_KEY` secret to the new private key. The next release signs every bundled mapping again
   with it.
3. Drop the old key from `PUBLIC_KEYS` only when no build still needed is signed with it alone: files that left
   `master` keep their old signatures.

A client verifies against every key in its list, so releases from step 1 on accept both. Releases before step 1 accept
only the old key, so they stop getting newly published mappings once the secret changes.

## Versions

`version.txt` holds the release line, such as `0.1.0`.
[`.github/scripts/release-version.sh`](../../.github/scripts/release-version.sh) turns it into the version of each
build:

* The first release of a line is the version as written. Each release after it is the next patch above the highest
  `v<major>.<minor>.*` tag: with `2.1.0` in the file, pushes release 2.1.0, 2.1.1, 2.1.2 and so on.
* To start a new line, change the file to `2.2.0` or `3.0.0` and push. That push releases 2.2.0 (or 3.0.0), and the
  ones after it 2.2.1, 2.2.2 and so on. A patch other than 0 works too: `2.2.5` releases 2.2.5, then 2.2.6.
* A commit that already has a release tag keeps its version. Running the workflow again for it, by re-running the run
  or with **Run workflow** on `master`, republishes that release's files and notes rather than making a new one.
* Only `master`'s newest commit is released. A run for an older commit that was never released, such as a re-run of a
  failed run after more pushes, builds it as a `-SNAPSHOT` and leaves the release to the newest commit's run.
* Builds that aren't released, pull requests and other branches, get the version `master` would release next with
  `-SNAPSHOT` appended, such as `2.1.3-SNAPSHOT`. Local builds get `version.txt`'s version with `-SNAPSHOT`
  (`settings.gradle` sets it unless `-Pversion` is passed).

The workflow passes the version to Gradle as `-Pversion`, so the file names and the version on the **Kraken** tab show
it. `version.txt` must hold three numbers without leading zeros; the workflow fails on anything else.

## Cutting a Release

Push or merge to `master`. When the run passes, the release appears under **Releases**, marked as the latest. To push
without releasing, put `[skip ci]` in the commit message: GitHub then runs no workflow for that push, and the next push
that runs one lists its commits as well.

`master`'s runs go one at a time, so each one sees the tag of the release before it. If several pushes arrive while a
run is going, GitHub runs only the newest of the waiting ones, whose release lists the skipped pushes' commits too.

If a release's run fails, fix the cause and push again, or re-run the failed jobs. A run that stopped while uploading
leaves a draft release, which the next run for the same version deletes before publishing its own. Publishing fails
rather than replace the files of a release tagged on another commit, which happens if an old run's failed jobs are
re-run after a newer commit took its version: run the workflow on `master` instead.

Each release can read only the game versions it carries mappings for (`api/src/main/resources/mappings/`). When the
game updates, merge the new mapping (see [Mapping a new game build](../updater.md) and the
[Native mappings workflow](mapping-ci.md)): that merge releases it, so players get it.

## Packaging

[`client/packaging.gradle`](../../client/packaging.gradle) builds the app with the JDK's `jpackage`:

```powershell
./gradlew :client:packageImage       # the app folder: client/build/jpackage/image/Kraken/Kraken.exe
./gradlew :client:packageZip         # that folder zipped: client/build/jpackage/zip/
./gradlew :client:packageInstaller   # the setup .exe: client/build/jpackage/installer/ (needs WiX Toolset 3)
./gradlew :client:packageRelease     # all three release files, renamed, in client/build/release/
```

They need the JDK 21 the build compiles with, which carries `jpackage` and `jdeps`, and the C++ toolchain for the DLL,
as every client build does. The installer also needs [WiX Toolset 3](https://github.com/wixtoolset/wix3/releases)
(the runner has 3.14) on `PATH` or in its default folder.

The app folder:

```
Kraken/
  Kraken.exe   starts the bundled Java with the app's classpath and main class
  app/         Kraken.cfg, the client jar (kraken_hook.dll and kraken.properties inside), the API jar (the
               mappings inside) and the libraries
  runtime/     Java 21, cut down by jlink to the modules the jars use
```

The tasks:

| Task | What it does |
|---|---|
| `stageApp` | Copies the client jar and its runtime classpath into `build/jpackage/input` |
| `packageImage` | Runs `jdeps --print-module-deps` over those jars to find the JDK modules they link against, adds the ones in `extraModules`, and has `jpackage --type app-image` build the launcher and a runtime of just those modules. It prints the list |
| `packageZip` | Zips the folder, with the files in a fixed order and without timestamps, so the same inputs give the same zip |
| `installerArt` | Draws the installer's pictures from `kraken.png` into `build/jpackage/installer-art`: `banner.bmp` (493×58, across the top of each page) and `dialog.bmp` (493×312, behind the welcome and finish pages) |
| `packageInstaller` | Has `jpackage --type exe` wrap the folder in a per-user installer, with the logo as the setup `.exe`'s icon and the `installerArt` pictures in its dialogs |
| `packageRelease` | Collects the zip, the installer and the API jar into `build/release`, named for the release |

Things to keep in mind when changing them:

* **Runtime modules.** jdeps can't see a module a library reaches only by reflection or a service loader. Such a
  module goes in `extraModules`; `jdk.crypto.ec` is there because HTTPS servers need its ciphers. A missing one shows up
  as a `NoClassDefFoundError` or a missing provider in the packaged app that `:client:run` doesn't have. Check a new
  dependency by running `packageImage` and starting `Kraken.exe`.
* **The version.** `jpackage` and Windows Installer take up to three numbers, so the app version is the leading
  numbers of the project version: `0.1.0-SNAPSHOT` packages as 0.1.0. Windows Installer allows at most 255 for the
  major and minor numbers and 65,535 for the patch.
* **The upgrade UUID.** `upgradeUuid` tells Windows Installer that every Kraken installer is the same product, so a
  newer one replaces the installed version. Changing it makes new installers install beside the old one.
* **The installer's pictures.** jpackage has no option for the pictures in the installer's dialogs, so by default they
  are WiX's own, a red disc. `packageInstaller` passes `client/src/packaging/windows` as jpackage's `--resource-dir`,
  and the `main.wxs` there replaces jpackage's: it is JDK 21's copy with two `WixVariable` lines added, which point
  WiX at the `installerArt` pictures through the `KRAKEN_INSTALLER_ART` environment variable. jpackage reports
  `Using custom package resource [Main WiX project file]` with `--verbose`. When the build moves to a newer JDK, copy
  that JDK's `main.wxs` (`jimage extract --include regex:.*/resources/main.wxs --dir <dir> <jdk>/lib/modules`) and
  add the two lines again, since jpackage fills in the template's variables itself. The pictures are drawn from
  `kraken.png`, so they follow the logo.
* **The icon.** `client/src/packaging/kraken.ico` holds `client/src/main/resources/kraken.png` at 16 to 256 pixels.
  `Kraken.exe` and the setup `.exe` use it, and Add or Remove Programs shows `Kraken.exe`'s. Regenerate it when the
  logo changes:

  ```bash
  python -c "from PIL import Image; Image.open('client/src/main/resources/kraken.png').convert('RGBA').save('client/src/packaging/kraken.ico', sizes=[(s, s) for s in (16, 20, 24, 32, 40, 48, 64, 128, 256)])"
  ```

* **Java options.** The launcher passes Java the options in `app/Kraken.cfg`'s `[JavaOptions]` section, which
  `packageImage`'s `--java-options` would add to. The app needs none today.

## Before Players Can Download It

* **Who can see it.** A release's files are visible to the people who can see the repository. The repository is
  public, so anyone can download them; if it went private, players without access couldn't.
* **Signing.** The launcher and the installer aren't code-signed, so Windows SmartScreen warns about an unknown
  publisher the first time they run, until the player chooses **More info** > **Run anyway**. Signing them needs a
  code-signing certificate and a `signtool` step after `packageImage` and after `packageInstaller`.
