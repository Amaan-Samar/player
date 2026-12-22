# Player — dual-platform audio & video player

A local-first audio and video player that ships as two apps from one repository:

- **Web app** (`web/`) — a static, framework-free TypeScript app that runs entirely in the browser
  and deploys to Cloudflare Pages as-is.
- **Android app** (`android/`) — a native Kotlin / Jetpack Compose / Media3 app with background
  playback, notification and lock-screen controls.

Both platforms implement the same feature set and the same rule-based auto-playlist engine, which
is specified once in [`shared/rule-engine-spec.md`](shared/rule-engine-spec.md) and verified against
shared cross-platform test vectors in [`shared/testdata/rule-cases.json`](shared/testdata/rule-cases.json).
Your media and library data stay on your device — nothing is uploaded to a server.

---

## Features

- **Local library** — import audio/video files (or add a direct media URL on the web), with
  automatic metadata extraction (title, artist, album, genre, year, duration, cover art), language
  normalization, and duplicate detection.
- **Playback** — play/pause, seek, previous/next, volume/mute, shuffle, repeat (off / all / one),
  favorites, history, and video fullscreen. Playback queue state is respected across the library,
  manual playlists, auto playlists, favorites and history.
- **Manual playlists** — create, rename, delete, add/remove tracks, and reorder tracks.
- **Auto playlists (rules)** — generated automatically from the tracks in your library:
  - **Duration buckets** (half-open ranges): Short `[0, 10 min)`, Medium `[10, 30 min)`,
    Long `[30 min, 1 h)`, Extended `[1 h, 2 h)`, Marathon `≥ 2 h`.
  - **Language playlists** — one per language present in your library (from file tags or manual
    edits), plus a dedicated built-in **Unknown Language** playlist.
  - **Combined playlists** (optional, **off by default**) — duration × language, e.g.
    “Short Japanese”, “Long English”.
  - **Enable / disable** any rule. Disabled rules are not materialized and do not count toward the
    50-auto-playlist cap.
  - **Pins** — force a track into (pin in) or out of (pin out) an auto playlist without editing the
    rule. Removing a pin returns the track to rule-based membership.
  - **Rules screen** — view all rules, track counts, conditions, warnings, pins and the combined
    toggle. Rule definitions themselves are fixed and data-driven (no custom rule builder in v1).
- **Dark, responsive UI** — desktop sidebar layout and mobile bottom-tab layout on the web; Compose
  Material 3 with edge-to-edge dark theme on Android.
- **Background playback on Android** — Media3 `MediaSessionService` foreground service with media
  notification, lock-screen/headset controls, audio-focus loss pause, and continued playback when
  the app leaves Recents.

---

## Repository layout

```
.
├── Readme.md
├── LICENSE
├── shared/                       # Cross-platform contract
│   ├── rule-engine-spec.md       # Canonical rule-engine semantics
│   └── testdata/rule-cases.json  # Shared test vectors (both platforms run these)
├── web/                          # Static web app (vanilla TS + esbuild)
│   ├── index.html
│   ├── src/
│   │   ├── core/                 # Models, language table, rule engine, queue logic, formatters
│   │   ├── data/                 # IndexedDB, metadata extraction, AppStore
│   │   ├── player/               # HTML5 media engine + Media Session integration
│   │   ├── ui/                   # Views, components, modals, keyboard shortcuts, icons
│   │   ├── main.ts               # Bootstrap
│   │   └── styles.css
│   ├── public/                   # favicon.svg, manifest, Cloudflare _headers
│   ├── scripts/build.mjs         # Build / watch / static dev server
│   ├── tests/                    # Node test runner tests (rules + queue + shared vectors)
│   ├── wrangler.toml             # Optional Cloudflare Pages config
│   ├── package.json
│   └── tsconfig.json
└── android/                      # Native Android app (see android/README.md)
    ├── app/src/main/java/com/amaan/player/
    │   ├── core/                 # Pure Kotlin rule engine + language tables
    │   ├── data/                 # Room entities/DAOs, metadata extractor, repository
    │   ├── playback/             # PlaybackService (Media3) + PlayerConnection
    │   └── ui/                   # Compose screens, components, theme, ViewModel
    ├── app/src/test/…            # Unit tests running shared vectors
    ├── README.md
    └── gradlew
```

---

## Rule engine (shared by both platforms)

The web (`web/src/core/rules.ts`) and Android (`android/app/src/main/java/com/amaan/player/core/RuleEngine.kt`)
implementations are driven by the same specification and test vectors. See
[`shared/rule-engine-spec.md`](shared/rule-engine-spec.md) for the full definition.

Key semantics:

- **Rule shape** — a declarative condition over `duration` and/or `language` (`all`, `duration`
  comparisons `gte`/`lt`/`eq`, `language` comparisons `eq`/`neq`), stored with `enabled`, `builtin`,
  `autoGenerated`, `language`, `durationBucketId` and timestamps.
- **Duration buckets** — half-open `[min, max)` in seconds: Short `[0, 600)`, Medium `[600, 1800)`,
  Long `[1800, 3600)`, Extended `[3600, 7200)`, Marathon `[7200, ∞)`. Live streams, missing,
  non-finite, zero or negative durations never match duration conditions.
- **Language** — raw tags/names are normalized to canonical lowercase codes (32-language table with
  aliases and native names). `language eq "__unknown__"` matches tracks with no language; `neq`
  never matches missing languages.
- **Generated rules** — `language-<code>` rules are created for languages present in the library
  (sorted ascending). Built-in rules are the five duration rules plus `language-unknown`
  (“Unknown Language”, condition `language eq "__unknown__"`). When combined playlists are enabled,
  `combined-<bucket>-<lang>` rules are generated for each language. The total auto-playlist limit
  is 50 (counting all rules, enabled or not); rules generated beyond the cap are skipped and
  reported as warnings. Disabled rules are not materialized.
- **Overrides (pins)** — keyed by `(playlistId, trackId)` with mode `include` or `exclude`;
  last write wins, and pinned tracks are appended in first-occurrence order. Overrides for removed
  rules or tracks are cleaned up automatically.
- **Conformance tests** — `web/tests/rules.test.ts` (33 tests total incl. queue tests) and Android's
  `RuleEngineVectorsTest` (7 tests) both execute the cases from `shared/testdata/rule-cases.json`.

---

## Web app (`web/`)

A static single-page app with **no UI framework** and **no server**. Everything (library, files,
playlists, rules, pins, history, settings) is stored locally in the browser via IndexedDB, with
cover art and metadata cached on import. The HTML5 `<video>` element handles both audio and video
playback; the Media Session API exposes lock-screen/hardware controls where supported.

### Requirements

- **Node.js 22.18+ (or 24 LTS)** — tests run `.ts` files directly with Node's native type stripping.
- npm (uses `package-lock.json`).

### Develop

```bash
cd web
npm ci
npm run dev        # rebuilds on change and serves http://127.0.0.1:5173
```

Other scripts:

```bash
npm run build      # production build -> web/dist
npm run watch      # rebuild on change without serving (node scripts/build.mjs --watch)
npm test           # Node test runner: rule engine, shared vectors, queue logic
npm run typecheck  # tsc --noEmit
npm run check      # typecheck + tests + build
```

`npm run dev` serves `web/dist` with an SPA fallback (`PORT`/`HOST` env vars override the defaults
`5173` / `127.0.0.1`), so hash routes like `#/rules` work on refresh in production as well.

### Deploy to Cloudflare Pages

The production build is pure static files in `web/dist`, ready for any static host. For
Cloudflare Pages, either connect the GitHub repo or use Wrangler:

**Git integration (recommended):**

| Setting | Value |
| --- | --- |
| Root directory | `web` |
| Build command | `npm run build` |
| Build output directory | `dist` |
| Environment variable | `NODE_VERSION=22` (or `24`) |

**Wrangler CLI (from `web/`):**

```bash
npm run build
npx wrangler pages deploy dist --project-name player-web
```

`web/wrangler.toml` already declares `pages_build_output_dir = "./dist"`, and
`web/public/_headers` sets a strict Content-Security-Policy and revalidation caching for
`/assets/*` (asset filenames are stable, so new deployments take effect immediately). No Cloudflare
credentials are needed for local development; deployment is left to the repository owner.

### Using the web app

- Add media with **Add media** (multi-file picker) or drag files anywhere onto the page. Audio and
  video formats supported by your browser can be played (MP3, AAC/M4A, FLAC, WAV, OGG/Opus, MP4,
  WebM, etc.).
- **Add URL** adds a direct `http(s)` media link. The remote server must allow cross-origin
  playback for the browser to load/play it; duration is probed when possible.
- Edit metadata (including language) from the pencil button on any row. Language supports free
  text codes/names (e.g. `en`, `English`, `日本語`, `Tamil`) and is normalized on save.
- Use **Auto Rules** to toggle combined playlists and enable/disable rules; open any auto playlist
  to see its rule, play/shuffle it, pin tracks in or out, or remove pins.
- Keyboard shortcuts: `Space` play/pause, `←`/`→` seek ±5 s, `↑`/`↓` volume, `M` mute,
  `S` shuffle, `R` cycle repeat, `F` favorite current track, `Esc` close overlay/modal.

### Web limitations

- Storage is local to one browser profile and subject to browser quota; clearing site data removes
  the library. There is no sync across devices.
- Remote URLs depend on the host's CORS headers and availability; files and URLs may fail to play if
  the browser lacks the required codec.
- Language is taken from metadata/manual edits only — there is no audio-based language detection
  (deferred to v2).
- The language input is free text normalized against the built-in 32-language table; unknown valid
  codes pass through as their lowercase code.

---

## Android app (`android/`)

Native Kotlin app using Jetpack Compose Material 3, Room, and Media3 (ExoPlayer + MediaSession).
See [`android/README.md`](android/README.md) for the full architecture and component notes.

### Prerequisites

- **JDK 17** (required by AGP 8.2.1 / Kotlin 1.9.24).
- **Android SDK** with Platform 34 and Build-Tools 34.0.0, exposed via `ANDROID_HOME` /
  `ANDROID_SDK_ROOT` or an untracked `android/local.properties` (`sdk.dir=/path/to/android-sdk`).
- Network access on the first build for Gradle dependencies (Gradle 8.2.1 wrapper included).

### Build & test

From `android/`:

```bash
# Unit tests (shared rule vectors + JSON mapping) and debug APK
./gradlew testDebugUnitTest assembleDebug --no-daemon --console=plain

# Only tests
./gradlew testDebugUnitTest --no-daemon

# Only APK
./gradlew assembleDebug --no-daemon
```

Use `JAVA_HOME=/path/to/jdk17` if JDK 17 is not the default JDK.

- **Debug APK output:** `android/app/build/outputs/apk/debug/app-debug.apk`
  (package `com.amaan.player`, versionName `1.5.0`, minSdk 26, targetSdk 34).
- **Test reports:** `android/app/build/reports/tests/testDebugUnitTest/index.html`
  (13 tests: 7 rule-engine vector tests + 6 rule JSON tests).

### Install on a device

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Or copy the APK to the device and open it (allow installing from unknown sources for the file
manager). On first launch, grant the notification permission (Android 13+) so the playback
notification is visible.

### Android features & behavior

- **Library** — multi-file import via the Storage Access Framework (`OpenMultipleDocuments`), so no
  broad storage permission is needed. Files are referenced by persisted `content://` URIs (not
  copied), deduplicated by SHA-256, with tags from `MediaMetadataRetriever` and embedded artwork or
  a video frame poster cached at ≤512 px.
- **Playback** — ExoPlayer owned by `PlaybackService` (`MediaSessionService`), with a Media3 media
  notification and lock-screen/headset controls. Audio focus loss pauses playback; becoming noisy
  pauses playback; the foreground service keeps playing when the task is swiped away.
- **Battery optimization** — stock Android keeps the foreground media service alive. Aggressive
  OEM skins (Xiaomi, Huawei, OPPO/OnePlus, vivo, Samsung, etc.) may still kill background services;
  see the OEM battery-optimization checklist in [`android/README.md`](android/README.md)
  (allow notifications, set battery usage to Unrestricted, enable autostart, lock the app in
  Recents).
- **Same rule engine & UI flows** as the web app: manual playlists, auto playlists with
  enable/disable + combined toggle + pins, favorites, history, metadata editing with language
  normalization, dark Compose Material 3 UI, mini-player and full-screen Now Playing with
  fullscreen video.

### Android limitations

- `MediaMetadataRetriever` does not expose a language tag, so imported tracks start as Unknown
  Language until you set the language in the metadata editor.
- Local files only — no network URL streaming on Android.
- No custom rule builder; rule enable/disable, combined toggle and pins are available in the UI.
- The build environment had no emulator/device, so runtime playback, SAF import and notification
  behavior were verified through compilation, unit tests and static APK/manifest inspection rather
  than on-device execution.
- The debug APK is signed with the debug key; production distribution requires your own release
  signing configuration.

---

## Data model (shared concepts)

| Concept | Web storage | Android storage |
| --- | --- | --- |
| Tracks | `tracks` object store (metadata) + `files` store (original file `Blob`) | `tracks` table + persisted `content://` URI |
| Manual playlists | `playlists` (ordered track IDs) | `playlists` + `playlist_tracks` |
| Auto rules | `rules` | `auto_playlist_rules` |
| Auto memberships | `autoMembership` (recomputed materialization) | `auto_playlist_members` |
| Pins / overrides | `overrides` keyed by `playlistId + trackId` | `overrides` |
| History | `history` (capped at 200) | `history` (capped at 200) |
| Settings | `settings` (`combinedPlaylistsEnabled`, `shuffle`, `repeat`, `volume`) | `player_prefs` SharedPreferences (`combined_playlists_enabled`); shuffle/repeat live in the playback session |

Auto-playlist memberships are always derived from tracks + rules + overrides and are recomputed
whenever any of those change or combined playlists are toggled.

---

## Known limitations & possible v2 work

- **Language auto-detection** from audio/metadata heuristics is not implemented (v1 uses metadata
  and manual edits only; unknown language gets its own playlist).
- **Custom rule builder** is intentionally out of scope; rules are fixed and data-driven with
  enable/disable and pins.
- **Combined playlists** are optional and off by default, capped by the global 50 auto-playlist limit.
- **No cloud sync / accounts** — the web app is local-first and the Android app is local-only.
- Android release signing, an on-device smoke test, and optional custom rule UI remain for a later
  iteration.

---

## License

See [`LICENSE`](LICENSE).
