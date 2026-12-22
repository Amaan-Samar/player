# Player — Android app

Native Android client for the dual-platform Player project. It is a local audio/video player
(`com.amaan.player`, minSdk 26, targetSdk 34) built with Kotlin, Jetpack Compose Material 3,
Room and Media3 (ExoPlayer + MediaSession). Auto-playlist membership is computed by a pure-Kotlin
rule engine that mirrors `../shared/rule-engine-spec.md` and is verified against the shared
vectors in `../shared/testdata/rule-cases.json`.

## Prerequisites

- **JDK 17** (required by AGP 8.2.1 / Kotlin 1.9.24). Point `JAVA_HOME` at it or have it on `PATH`.
- **Android SDK** with Platform 34 and matching Build-Tools. Either export `ANDROID_HOME` /
  `ANDROID_SDK_ROOT` or create `local.properties` with `sdk.dir=/path/to/android-sdk`
  (`local.properties` is git-ignored).
- Gradle is provided by the wrapper (`gradle/wrapper/gradle-wrapper.properties` pins Gradle 8.2.1
  with `-all.zip`). No system Gradle install is needed.
- An internet connection on the first build so Gradle can resolve dependencies.

## Build and test

Run from the `android/` directory (on low-memory machines `--no-daemon` avoids a lingering daemon;
heap limits are already set in `gradle.properties`):

```bash
# Unit tests (rule-engine vectors + JSON mapping) and debug APK
JAVA_HOME=/path/to/jdk17 ./gradlew testDebugUnitTest assembleDebug --no-daemon --console=plain

# Only run the unit tests
JAVA_HOME=/path/to/jdk17 ./gradlew testDebugUnitTest --no-daemon

# Only build the debug APK
JAVA_HOME=/path/to/jdk17 ./gradlew assembleDebug --no-daemon
```

Outputs:

- APK: `app/build/outputs/apk/debug/app-debug.apk`
- Test reports: `app/build/reports/tests/testDebugUnitTest/index.html`
- Unit test XML: `app/build/test-results/testDebugUnitTest/`

The vector tests locate `shared/testdata/rule-cases.json` relative to the module directory
(`../../shared/testdata/rule-cases.json`, with fallbacks), so keep the `android/` folder next to
`shared/` in the repository. They cover every `computeCases` and `syncCases` entry plus the
language normalization table.

## Architecture

```
app/src/main/java/com/amaan/player/
├── core/       Pure Kotlin rule engine (no Android dependencies)
│   ├── Models.kt       Track, RuleCondition, AutoPlaylistRule, Override, Membership, ComputeResult, SyncResult
│   ├── RuleEngine.kt   validate/normalize, evaluateCondition, computeMemberships, syncGeneratedRules, defaults
│   ├── Languages.kt    Language normalization + display names (32 languages + pass-through)
│   └── RuleJson.kt     JSON (de)serialization for rule conditions stored in Room
├── data/       Persistence and the materialization pipeline
│   ├── Entities.kt     Room entities: tracks, playlists, playlist_tracks, auto_playlist_rules,
│   │                   auto_playlist_members, overrides, history
│   ├── Daos.kt         DAOs + Flow queries and transactions
│   ├── AppDatabase.kt  Room database (singleton, `player.db`)
│   ├── MetadataExtractor.kt  SAF/content:// import: SHA-256 dedupe key, MediaMetadataRetriever
│   │                         tags, embedded cover art or video frame poster (512px JPEG in filesDir)
│   └── MusicRepository.kt    Single source of truth for mutations + recompute pipeline
├── playback/   Media3 playback
│   ├── PlaybackService.kt    MediaSessionService + ExoPlayer, foreground notification, history hook
│   └── PlayerConnection.kt   App-scoped MediaController bridge exposing playback StateFlows
├── ui/         Jetpack Compose Material 3 (dark) UI
│   ├── AppViewModel.kt       StateFlows from Room, import progress, toast messages, playback actions
│   ├── PlayerAppUi.kt        Root scaffold: state-based navigation, bottom bar, persistent MiniPlayer
│   ├── Format.kt             Time/duration/rule formatting helpers
│   ├── components/Common.kt  TrackRow, artwork, badges, dialogs, MiniPlayer, empty states, pickers
│   ├── theme/Theme.kt        Dark color scheme + typography
│   └── screens/              Library, Playlists, manual/auto Playlist detail, Favorites, History,
│                             Rules, Now Playing
├── PlayerApp.kt   Application subclass (manual DI: database, repository, player connection)
└── MainActivity.kt  Single-Activity host (`singleTask`, edge-to-edge, dark system bars)
```

### Data flow

- **Rules are the source of truth** for auto playlists. `MusicRepository.recompute()` runs under a
  mutex and inside a Room transaction: load tracks/rules → `RuleEngine.syncGeneratedRules` (adds
  missing generated rules, removes orphaned ones, persists rule changes) → delete overrides for
  removed rules → `RuleEngine.computeMemberships` → replace `auto_playlist_members` and update
  `lastComputedAt`. It runs on first launch, after every import, metadata edit, track delete, rule
  toggle/change and pin change, and when the combined-playlist setting is toggled.
- **Manual playlists** keep an explicit ordered `playlist_tracks` table (add, remove, reorder).
- **Favorites / History** are per-track flags and a capped (200) play log. History is recorded in
  `PlaybackService` when the active media item changes (consecutive repeats of the same track are
  collapsed).
- **Pins/overrides** (`include` / `exclude`) are stored with a `createdAt` timestamp; batch pinning
  uses strictly increasing timestamps so multi-select order is deterministic.
- **Combined playlists** setting is persisted in `player_prefs` SharedPreferences and passed to
  `RuleEngine` during recompute; warnings (e.g. rule cap / combined-playlist cap) are shown in the
  Rules screen.
- **Import** goes through the Storage Access Framework (`OpenDocument` / `OpenMultipleDocuments`),
  so no broad storage permission is needed. Files are never copied: the app stores the persisted
  `content://` URI and reads it through `ContentResolver`/ExoPlayer. Duplicate content (same
  SHA-256) is skipped.

### Screens

- **Library**: search, import progress, track rows with favorite toggle and overflow menu (play,
  add to playlist, edit metadata, delete), play all / shuffle.
- **Playlists**: manual playlists (create, rename, delete) and auto playlists (rule-driven, toggle
  enable, open detail, pin).
- **Playlist detail**: Play / Shuffle / Add tracks (manual) or Pin tracks (auto); track reordering
  in manual playlists; pin/unpin and pin-out controls in auto playlists.
- **Favorites**: favorited tracks with play/shuffle.
- **History**: recently played tracks, clear history.
- **Rules**: read-only overview of generated rules with track counts, enable/disable switches,
  combined-playlist (duration × language) toggle, recompute warnings, and links to auto playlists.
- **Now Playing**: artwork or video surface (Media3 `PlayerView`), seek, shuffle, repeat, favorite,
  volume, fullscreen video (landscape immersive with restore on exit/orientation change), and
  shared playback state with the persistent **MiniPlayer** shown above the bottom bar on root tabs.

## Background playback

- Playback is hosted by `com.amaan.player.playback.PlaybackService` in
  `app/src/main/java/com/amaan/player/playback/PlaybackService.kt`. It extends Media3
  `MediaSessionService`, owns the `ExoPlayer` instance and publishes a `MediaSession` so the
  system media controls/notification work while the UI is closed or the screen is off.
- The notification is provided by Media3's `DefaultMediaNotificationProvider` (channel
  `player_playback`) and playback starts as a foreground service. `onTaskRemoved` intentionally
  keeps the service/playback alive when the user swipes the app from Recents; playback stops only
  when the user pauses/stops or the system destroys the service.
- UI controls go through `PlayerConnection` (`MediaController` connected to the session in
  `PlayerApp`).
- Manifest declares `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`,
  `WAKE_LOCK` and `POST_NOTIFICATIONS`, plus the `PlaybackService` with
  `foregroundServiceType="mediaPlayback"` and the `androidx.media3.session.MediaSessionService`
  intent filter. On Android 13+ the app requests notification permission at startup so the media
  notification is visible.

### Battery optimization on aggressive OEMs

Stock Android (AOSP/Pixel) keeps a foreground media service running without extra steps. Some OEM
skins aggressively kill or freeze background apps/services (Xiaomi MIUI/HyperOS, Huawei
EMUI/HarmonyOS, OPPO/OnePlus/Realme ColorOS, vivo Funtouch/OriginOS, Samsung One UI). If playback
stops after the screen turns off, lock the screen or the app leaves Recents, tell users to:

1. Allow **Notifications** (Android 13+) so the media notification/foreground service is visible.
2. Set the app's battery usage to **Unrestricted / Don't optimize** (Settings → Apps → Player →
   Battery → Unrestricted, or the system dialog via
   `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` if the variant permits it).
3. Enable **Autostart / background activity** for Player in the OEM's security/battery manager.
4. In Recents, lock Player (or disable "remove tasks" battery cleaning) so swiping doesn't kill it.
5. Exclude Player from any OEM "deep sleep"/"power saving" mode.

The app does not force-disable system battery optimization itself; it keeps playback in a
foreground service and asks for the notification permission so the system grants the expected
foreground priority.

## Known limitations / notes

- `MediaMetadataRetriever` does not expose a language tag on Android, so imported files start with
  **language unknown (`null`)**; users set the language in the track metadata editor (free text
  with normalization + suggestions such as `English`, `Hindi`, `Tamil`, `Korean`, ...).
- Playback is local-files only (SAF `content://` URIs); there is no network streaming.
- Rule editing in the UI is limited to the fields exposed by the Rules screen (enable/disable each
  generated rule and toggle combined playlists); there is no rule-builder form. The full condition
  model and JSON mapping live in `core/` and are covered by unit tests.
- No emulator/device was available in the build environment, so runtime behavior (audio/video
  playback, notification, SAF import) was verified by compilation, unit tests and static manifest
  inspection rather than on-device execution.
