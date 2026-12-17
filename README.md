# Gallery

An offline photo and video gallery for Android. Browse, search, edit and organise everything on
your phone, with on-device face grouping and object search, and without a single byte leaving the
device.

![Android 11+](https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4)
![Offline](https://img.shields.io/badge/network-none-success)

## Features

- **Timeline.** All photos and videos grouped by day, with a fast scroller that shows the date
  while you drag.
- **Memories.** "1 year ago" style highlights at the top of Photos, played as full-screen stories.
- **Collections.** Favorites, Videos, Recently added, Places, Duplicates, Trash, your own albums, and
  every device folder. You choose which folders appear in the timeline.
- **Places.** Photos with a location are grouped by town, using a list of towns stored in the app.
- **Duplicates.** Finds copies and similar shots. Nothing is removed unless you pick it.
- **People.** Faces are detected and grouped by person on the device. Name people, merge or hide groups, or
  reset everything.
- **Search.** Find photos by what's in them (food, pets, beaches, buildings, and so on), by words in
  the photo, by person, place, month, folder or file name.
- **Viewer.** Swipe between items, pinch to zoom, play videos, and see details: date, size,
  resolution, folder and location.
- **Editor.** Crop with aspect presets, rotate and flip, adjust brightness, contrast, saturation,
  warmth and vignette, and apply filters (Vivid, Warm, Cool, Mono, Noir, Sepia, and more). The
  original is never touched: edits are saved as a copy. Videos can be trimmed and muted.
- **Organise.** Multi-select by item or by day, then share, favorite, move or copy to another
  folder, rename, or move to Trash (restorable).
- **Widgets.** Memories, People and Album photo widgets for the home screen.
- **Opens files from other apps.** "Open with Gallery" works for images and videos.
- **Your choice of access.** Works with full access or with only the photos you pick (Android 14+).
  With "Skip confirmation dialogs" (Android 12+), edits and deletes don't ask every time.
- **Material 3.** Light and dark themes and dynamic color.

## Privacy

Gallery is offline by design:

- The app has **no `INTERNET` permission**. The manifest strips it from every library, so no code
  in the app can reach the network.
- Image labelling (ML Kit) and face recognition (AdaFace IR-18 on LiteRT) run on bundled models.
  Nothing is downloaded and nothing is uploaded.
- The library's telemetry service is removed at build time. There are no analytics and no crash
  reporting.
- App data (face names, search index, settings) is excluded from cloud backup and device transfer.

## Requirements

| To | You need |
| --- | --- |
| Run the app | Android 11 (API 30) or newer, arm64 (debug builds also run on x86_64) |
| Build it | JDK 17 or newer (21 recommended), Android SDK with platform 37 |
| Develop | A recent Android Studio, or any editor plus the Gradle wrapper |

## Getting started

### 1. Get the code

```bash
git clone https://github.com/yuuge7/gallery.git
cd gallery
```

### 2. Set up the Android SDK

**With Android Studio:** open the project folder. Studio creates `local.properties` and offers to
install anything that's missing (SDK Platform 37, build tools).

**Without Android Studio:** install the
[command-line tools](https://developer.android.com/studio#command-line-tools-only), then:

```bash
sdkmanager "platforms;android-37" "platform-tools"
yes | sdkmanager --licenses
```

and point Gradle at the SDK, either with `ANDROID_HOME` or a `local.properties` file in the
project root:

```properties
# macOS / Linux
sdk.dir=/home/you/Android/Sdk
# Windows (escape the colon, forward slashes)
sdk.dir=C\:/Users/you/AppData/Local/Android/Sdk
```

`local.properties` is machine-specific and gitignored.

### 3. Build and run

```bash
./gradlew assembleDebug                 # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug                  # build and install on a connected device or emulator
```

On Windows use `gradlew.bat` (or `.\gradlew` in PowerShell).

The first launch asks for access to photos and videos. Searching and face grouping start indexing in
the background. Both can be turned off in Settings.

## Development

### Checks

Run these before opening a pull request. CI runs all of them, and the instrumented tests.

```bash
./gradlew testDebugUnitTest   # JVM unit tests
./gradlew lintDebug           # Android lint, must report 0 errors
./gradlew connectedDebugAndroidTest   # database migrations and file operations, on an emulator
./gradlew assembleRelease     # R8-minified build; catches shrinker issues debug builds hide
```

### Project layout

```
app/src/main/java/dev/yuuge7/gallery/
├── MainActivity.kt, ExternalViewerActivity.kt   launcher, and "Open with" from other apps
├── AppContainer.kt                              wiring: repositories, database, settings
├── data/
│   ├── MediaRepository.kt                       MediaStore queries, trash, favorites, move/copy, saving edits
│   ├── MediaFolders.kt                          which folders MediaStore accepts for photos and videos
│   ├── SettingsRepository.kt                    DataStore preferences
│   ├── Memories.kt                              memory selection
│   ├── search/                                  ML Kit labels, Room index, background worker
│   ├── faces/                                   face detection, AdaFace embeddings, grouping
│   └── library/                                 places, duplicates, albums, words in photos
├── widget/                                      home-screen widgets
└── ui/
    ├── GalleryRoot.kt                           tabs, permission flow, background indexing
    ├── grid/  viewer/  editor/                  timeline, full-screen viewer, photo editor
    ├── collections/  album/  people/            albums and people
    ├── search/  memories/  settings/
    └── common/                                  selection, dialogs, shared actions
app/src/main/assets/models/face_embedder.tflite     bundled face-embedding model
app/src/test/, app/src/androidTest/                 unit and instrumented tests
```

### Tech stack

Kotlin, Jetpack Compose (Material 3), coroutines and Flow, Room, DataStore, WorkManager, Coil 3
(thumbnails), Media3 ExoPlayer (video), ExifInterface, ML Kit image labelling and face detection,
LiteRT.

### Things worth knowing

- **Versions are pinned together.** AGP 9.4.1 bundles Kotlin 2.2.10, and the Compose compiler
  plugin and KSP must match it. Newer Compose BOM and Coil releases need compileSdk 37.1 or Kotlin
  2.4. Lint's "newer version available" warnings for them are expected.
- **`android.disallowKotlinSourceSets=false`** in `gradle.properties` is needed by KSP (Room) on
  AGP 9. Leave it in.
- **MediaStore rules.** Photos can only live under `DCIM/`, `Pictures/` or `Download/`, and videos
  also under `Movies/`. Files in `Download/` go through `MediaStore.Downloads`. See
  `MediaFolders.kt`.
- **Keep it offline.** Pull requests that add network access, analytics or remote models won't be
  merged.

## Contributing

1. Fork the repository and create a branch from `main`: `git checkout -b feat/short-description`.
2. Make your change, and add or update unit tests where it makes sense.
3. Run the [checks](#checks).
4. Write commit messages in [Conventional Commits](https://www.conventionalcommits.org/) style.
   Release notes are generated from them:

   | Prefix | Appears under |
   | --- | --- |
   | `feat:` | Features |
   | `fix:` | Bug fixes |
   | `perf:` | Performance |
   | `refactor:` | Refactoring |
   | `docs:` / `test:` / `build:` / `ci:` / `chore:` | their own sections |
   | anything else | Other changes |

   A scope is shown in bold (`fix(viewer): ...`), and `!` marks a breaking change (`feat!: ...`).
5. Open a pull request into `main` and describe what changed and how you tested it. Screenshots
   help for UI changes.

## Releases and versioning

Releases are fully automated by [`.github/workflows/release.yml`](.github/workflows/release.yml).
Each release has its own tag, a signed APK and a changelog built from the commit messages since the
previous release. Nothing is published unless the unit tests, lint and the instrumented tests
(including the database migration tests, on an emulator) pass first.

| Trigger | Version | Release type |
| --- | --- | --- |
| Push to `main` | latest tag with the patch bumped: `v1.4.2` becomes `v1.4.3` (the first one is `v1.0.0`) | Release |
| Pull request into `main` titled `Gallery vX.Y` (for example `Gallery v1.5` or `Gallery v.1.5`) | `vX.Y.0`, or the next free patch of `X.Y` | Pre-release |

- Every push gets a new version. A tag that already exists is never reused, so no release
  overwrites another one. Each new commit pushed to a pull request titled `Gallery vX.Y` makes
  another pre-release.
- A title with a patch number (`Gallery v1.5.2`) asks for that exact version, as long as it's free.
- The app's `versionName` is the tag without the `v`, and `versionCode` is
  `X*1000000 + Y*10000 + Z` (for example `1.5.2` is `1050002`), so newer releases install over
  older ones.
- Version numbers live in git tags, not in the source. Local builds report `0.0.0-dev`. To build a
  specific version yourself:
  `./gradlew assembleRelease -PappVersionName=1.5.2 -PappVersionCode=1050002`.
- Pull requests from forks are built by nobody: they don't get access to the signing key.

## Release signing

Android only installs an update if it is signed with the same key as the installed app. **If the
release key is lost, existing installs can never be updated**: users would have to uninstall
(losing face names and settings) and install again. Treat the key like a password.

### Files

The key lives in the project root and is **gitignored**. It never goes into the repository:

| File | What it is |
| --- | --- |
| `gallery-release.jks` | The keystore (PKCS12, RSA 4096, alias `gallery`, valid until 2054) |
| `keystore.properties` | Path, alias and passwords Gradle uses to sign release builds |

`keystore.properties` looks like this:

```properties
storeFile=gallery-release.jks
storePassword=...
keyAlias=gallery
keyPassword=...
```

When both files are present, `./gradlew assembleRelease` signs with the release key. Without them,
release builds fall back to the debug key, so contributors can still build everything.

Certificate SHA-256 fingerprint, to check that an APK was signed with the right key:

```
5D:AE:45:0F:93:BF:4C:85:02:C8:36:FB:DB:17:69:9B:02:65:D9:E1:D2:1F:48:4D:05:53:23:88:BC:92:B3:51
```

```bash
apksigner verify --print-certs Gallery-v1.0.0.apk   # in $ANDROID_HOME/build-tools/<version>/
```

### Back it up

Keep both files in at least two places that are not this computer, for example a password manager
that stores files (1Password, Bitwarden) or an encrypted drive. The GitHub secrets below can't be
read back, so they don't count as a backup.

### Use it on another machine

1. Clone the repository and finish [Getting started](#getting-started).
2. Copy `gallery-release.jks` and `keystore.properties` from your backup into the project root,
   next to `settings.gradle.kts`.
3. Check that it works:
   ```bash
   ./gradlew assembleRelease
   apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
   ```
   The signer should be `CN=yuuge7, O=yuuge7` with the fingerprint above.

### Set up the GitHub secrets (once per repository)

CI signs releases with secrets instead of files. In the repository, go to
**Settings → Secrets and variables → Actions** and add:

| Secret | Value |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | the keystore encoded as Base64 (commands below) |
| `SIGNING_STORE_PASSWORD` | `storePassword` from `keystore.properties` |
| `SIGNING_KEY_ALIAS` | `gallery` |
| `SIGNING_KEY_PASSWORD` | `keyPassword` from `keystore.properties` |

Or, with the [GitHub CLI](https://cli.github.com/), from the project root:

```bash
# macOS / Linux / Git Bash
base64 -w0 gallery-release.jks | gh secret set SIGNING_KEYSTORE_BASE64   # macOS: base64 -i gallery-release.jks
gh secret set SIGNING_STORE_PASSWORD --body "$(grep '^storePassword=' keystore.properties | cut -d= -f2-)"
gh secret set SIGNING_KEY_PASSWORD   --body "$(grep '^keyPassword='   keystore.properties | cut -d= -f2-)"
gh secret set SIGNING_KEY_ALIAS      --body gallery
```

```powershell
# Windows PowerShell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("gallery-release.jks")) | gh secret set SIGNING_KEYSTORE_BASE64
$p = Get-Content keystore.properties | ConvertFrom-StringData
gh secret set SIGNING_STORE_PASSWORD --body $p.storePassword
gh secret set SIGNING_KEY_PASSWORD   --body $p.keyPassword
gh secret set SIGNING_KEY_ALIAS      --body gallery
```

If a secret is missing, the release job stops with an error instead of publishing an APK signed with
the wrong key.

## Acknowledgements

- [AdaFace](https://arxiv.org/abs/2204.00964) (Kim et al.) for face embeddings: the IR-18 model trained on
  WebFace4M, weights from [CVLFace](https://huggingface.co/minchul/cvlface_adaface_ir18_webface4m),
  converted to LiteRT with int8 weights. The weights follow the training dataset's terms
  (WebFace260M: non-commercial research use).
- [ML Kit](https://developers.google.com/ml-kit) on-device image labelling and face detection
- [Coil](https://coil-kt.github.io/coil/), [Media3](https://developer.android.com/media/media3),
  [LiteRT](https://ai.google.dev/edge/litert)
