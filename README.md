# Couch Browser – Web browser for Android TV / Google TV

A lightweight fullscreen web browser for **Android TV 14 / Google TV 14** based on
Android WebView. The app is a **general-purpose browser**: it contains no site-specific
customizations or embedded content; the default bookmark tiles are ordinary editable
links. Only open websites for which you have permission to use them.

## Features

- **WebView with media support**: JavaScript, DOM and database storage, cookies
  (including third-party), autoplay without gesture requirement, passive mixed content (images/media),
  hardware acceleration
- **System fullscreen for videos**: `onShowCustomView`/`onHideCustomView` with a dedicated
  fullscreen container and Widevine/EME support (`RESOURCE_PROTECTED_MEDIA_ID`) for
  DRM-protected content. The virtual pointer remains available there and auto-hides after
  a short idle period.
- **Direct D-pad control (default)**: An injected spatial navigation script moves from
  element to element (links, buttons, inputs, videos, iframes), highlights the target
  with a focus outline, and activates it with OK via a real tap.
  - **iframes and embedded players**: iframes are focus targets and get a visible
    outline; OK taps the center of the iframe. If the focused element is removed or
    becomes invisible (e.g. a "Play" button replaced by the player iframe), focus
    recovery automatically selects the replacement element in the same position. OK on
    a large iframe/video opens the **built-in player**: if playback has not started yet,
    Play is tapped first and the native player opens as soon as the stream starts.
  - **Built-in player**: a Media3/ExoPlayer overlay plays captured HLS/DASH/progressive
    streams with its own controls (Pause/Play, Seekbar with current time left and total
    time right, Speed, Audio/Language, Subtitles). Video/audio candidates are collected
    from every frame (URL, duration, playback/load state, visibility, size) and merged
    with captured network streams. If more than one candidate remains, a scrollable
    selection dialog opens with the recommended stream first and initially focused;
    candidates inside the currently selected iframe are marked and preferred, while
    unloaded/stub players and very short preview clips (finite duration up to 6 s) are
    deprioritized. Placeholder clips (unloaded/errored DOM media, hidden short clips such
    as `stub.mp4`, or clearly named placeholder files) are omitted from the picker when a
    real candidate remains; they stay only as a fallback if nothing else exists.
    HLS master playlists collapse their same-directory video/audio child playlists so
    variants such as video-only or audio-only renditions are not offered as separate
    streams. Livestreams are detected separately (`duration === Infinity` or a live
    flag) and are never treated as short clips. Ended page videos restart from the
    beginning instead of resuming at the end. The last chosen speed
    is kept for the next video; livestreams start automatically at 1× speed and show a LIVE
    badge with seeking controls hidden. A buffering indicator and a retry/close panel cover
    loading and network errors, and audio focus / becoming-noisy events are handled. Playback
    position and play/pause state are transferred between the page/iframe and the native
    player in both directions (including nested iframes); canceled or failed opens restore
    the page player. When controls are hidden, Left/Right seek with growing steps on repeated
    presses/holds, Down selects the seekbar and Up opens the controls. Up from the button
    row reaches the seekbar, Down returns to the buttons, and Up from the top row or Down
    from the bottom button row hides the controls again; on the focused seekbar only
    Left/Right seek.
  - **Remote control color buttons**: Red = open/close toolbar, Green = reload (F5),
    Yellow = direct/pointer mode, Blue = built-in player on/off.
  - **Pointer mode**: toggle via the toolbar or the yellow color button; the D-pad moves a
    virtual pointer, OK taps at the pointer position, scrolling happens at the top/bottom
    screen edge. Scrolling prefers a scrollable element under the pointer (open menus,
    popups, lists) and falls back to the page only when there is none. The pointer can be
    moved all the way to every screen edge; edge scrolling does not stop the pointer from
    reaching the top or bottom. There is no floating burger menu icon on web pages; open
    the toolbar with the Red color button or by holding Back. In
    system fullscreen video, the pointer auto-hides after about 2.5 seconds of inactivity
    and reappears on the next D-pad/OK input.
- **Ad & tracking blocker**: Brave's `adblock-rust` engine runs natively via JNI for
  network blocking, cosmetic element hiding, scriptlet injection and `$redirect`
  resources. Filter lists are AdGuard DNS, HaGeZi PRO/LIGHT, StevenBlack, EasyList,
  EasyPrivacy, uBlock Origin (general, 2024–2026, quick-fixes, unbreak, badware, privacy,
  resource-abuse), EasyList Cookie, AdGuard Cookie Notices and
  Brave-specific/Android/first-party/sugarcoat/social/cookie lists (including Brave's
  ELC resource rules and cookie-notice exceptions); scriptlet and redirect resources come
  from Brave's `adblock-resources`. Requests are checked in
  `shouldInterceptRequest` and navigations in `shouldOverrideUrlLoading`; blocked scripts,
  stylesheets, images, and iframes receive inconspicuous stub responses (HTTP 200, CORS
  headers, empty script, transparent GIF/empty responses) or redirected data
  resources so pages do not hang on failed requests.
- **Cookie banner blocking**: EasyList Cookie and AdGuard Cookie Notices hide consent
  banners, overlays and backdrops, while Brave's ELC consent resource rules replace common
  consent-manager scripts (OneTrust, Cookiebot, Didomi, Sourcepoint, Usercentrics,
  CookieYes, Osano, TrustArc, Quantcast/InMobi, Google Funding Choices, etc.) with local
  rejection/consent stubs from `resources.json` so the banner never builds. Brave's
  cookie-notice exception list is included for its limited allowlisted cases. A compact
  built-in plus downloadable hosts list stays active as a fallback until the cached engine
  loads or when the native library is unavailable. The toolbar shield button toggles the
  blocker directly on/off (no extra dialog); filters update automatically on start, on
  resume and when protection is re-enabled (when older than 24 hours, missing, or when the
  filter-list configuration changed), with delayed automatic retries while the app is
  open if an update fails.
- **Anti-adblock protection (stealth)**: an injected script hides typical ad/bait elements
  and overlay notices ("adblocker detected / not allowed") without modifying the rest of
  the page, and provides neutral responses for typical ad globals and APIs used by
  detectors (`adsbygoogle`, `canRunAds`, `google.ima`, `window.open` return values,
  unchanged `getComputedStyle` values). Generic, with no reference to individual domains.
- **Popup blocker** (while the shield is enabled): `window.open` is disabled via a
  document-start script, `target=_blank` is redirected to the same window,
  `setSupportMultipleWindows(false)`, `onCreateWindow` returns `false`;
  `alert`/`confirm`/`prompt`/`beforeunload` dialogs are suppressed. With the blocker
  turned off, popups are allowed again (opened in the main window since the app has no
  tabs) and JavaScript dialogs are handled by the system WebView.
- **Protection against external apps**: `intent://`, `market://`, `tel:`, `whatsapp://`,
  etc. are blocked; only `http(s)` and internal web schemes are allowed
- **Last page memory**: remembers the last opened web page including its scroll position
  and restores it after an app restart or update; navigating to the home page clears the
  remembered page.
- **Idle player UI**: while a large video is actually playing, lingering controls are
  blurred and floating player widgets such as "Copy Embed" are hidden after about 2.5
  seconds and reappear on user interaction. Small embedded frames report their media
  state to the parent frame so this also works for cross-origin players.
- **In-app updater**: checks the project's GitHub releases for a newer version on startup
  (or manually via the update button in the toolbar). A new version is announced subtly by
  a red dot on the update button and a small pill next to the logo on the home page; no
  dialog and no toast open automatically. Opening the update dialog (via the update button or
  the home note) checks for a newer release; choosing "Download &amp; install" downloads the
  release APK over HTTPS, verifies its SHA-256 digest and size, and hands it to Android's
  package installer (including the "install unknown apps" permission flow on Android 8+).
  Release notes are shown formatted in the dialog.
- **Toolbar**: left group = Back, Forward, Reload, Home, History; address/search field;
  right group = bookmark, ad/popup blocker toggle, direct/pointer mode switch, built-in
  player, app update. When focused, a tooltip below the toolbar shows the button's
  function. History persists all visited pages across app restarts, shows titles and
  short URLs, filters them with a search field, opens an entry directly, and can be
  cleared.
  Open the toolbar with the Red color button or by holding Back (short Back still
  navigates back; Back closes the toolbar). All color-button actions are available in
  the toolbar: Reload (Green), direct/pointer mode (Yellow), built-in player (Blue), and
  closing is Back/Red.
- **Home page** with bookmark tiles (FMHY, SerienStream, and Filmo as defaults for fresh
  installs; hold OK on a tile to open a submenu with Open, Move bookmark, and Delete
  bookmark. Move mode highlights the tile and lets you reposition it with the D-pad, save
  with OK, or cancel with Back. Deleted bookmarks can be restored from the Undo bar)
- **Search** via DuckDuckGo (HTML variant) for entries that are not a URL
- **Downloads** via Android's `DownloadManager`
- Fullscreen, landscape, keep-screen-on, TV banner, and Leanback launcher entry

## Controls

| Button | Function |
|---|---|
| D-pad | In direct mode: move focus to the next element in the arrow direction. In the built-in player: navigate controls, Left/Right seek or adjust the focused seekbar; with controls hidden Down selects the seekbar and Up opens the controls. In pointer mode: move the pointer. In bookmark move mode: reposition the selected bookmark |
| OK / Enter | Activate or tap the focused element; in the built-in player activate the focused control; in menus, select entry; in the toolbar, edit the address field. On the home page, hold OK on a bookmark tile to open its submenu; in move mode, save the new order |
| Back | Close the built-in player → cancel bookmark move mode → exit system fullscreen → cancel address editing → close toolbar → exit page fullscreen → page back → start page → exit app |
| Red color button | Open/close toolbar (holding Back also opens the toolbar on remotes without color keys) |
| Green color button | Reload page (F5/Reload; closes the toolbar) |
| Yellow color button | Toggle direct/pointer mode |
| Blue color button | Built-in player open/close |
| Channel +/− or Page Up/Down | Scroll page by page in direct mode |

In the toolbar, the D-pad navigates normally between buttons. In view mode, the address
field is only a focus target: OK starts editing, clears the field, and opens the on-screen
keyboard; the Go button (or Enter) loads the address or starts the search. `Back` cancels
editing and shows the real page address again; pressing `Back` again closes the toolbar.
There is no floating menu icon on web pages anymore.

## Building

Requirements: JDK 17, Android SDK with platform 36, build tools and NDK 29
(`29.0.14206865`), Rust stable with the Android targets
(`aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`) and
`cargo-ndk` 4.1.2. On this machine it was built with Homebrew JDK 17:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
./scripts/build-adblock.sh   # builds libadblock_jni.so into app/src/main/jniLibs (gitignored)
./gradlew assembleDebug
# optional: ./gradlew testDebugUnitTest lintDebug
```

`./scripts/build-adblock.sh` builds `adblock-jni` for `arm64-v8a`, `armeabi-v7a` and
`x86_64`; set `ADBLOCK_ABIS` to restrict the ABI list. The native libraries are not
committed, so this step is required before a clean Gradle build (CI and the release
workflow run it automatically). The initial filter snapshot is committed as
`app/src/main/assets/adblock_seed.zip`; run `./scripts/build-adblock-seed.sh` to refresh
it from the current upstream lists.

The finished debug APK is located at `app/build/outputs/apk/debug/app-debug.apk`.

## Releases and in-app updates

Releases are built and published by `.github/workflows/release.yml`. Push a version tag
such as `v1.2.0` to start the workflow:

```bash
git tag v1.2.0
git push origin v1.2.0
```

The tag's version (without the leading `v`) is passed to Gradle as `versionName`; the
`versionCode` is derived from it (`major * 10000 + minor * 100 + patch`). The workflow
builds `app-release.apk`, publishes it as `CouchBrowser.apk` on the GitHub release, and
generates release notes from the commit subjects since the previous tag. The in-app
updater reads the published releases from
`https://api.github.com/repos/lennartabeln/CouchBrowser/releases?per_page=100`, picks the
newest version and prefers the `CouchBrowser.apk` asset. The update dialog aggregates the
release notes of every version strictly newer than the installed version up to the
newest one (generated "What's changed"/changelog boilerplate removed) so users can see
everything added since their last update.

For updates to install over an existing installation, every release must be signed with
the same stable key. Add these repository secrets in GitHub (Settings → Secrets and
variables → Actions):

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded release keystore (`.jks`/`.keystore`) |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias |
| `ANDROID_KEY_PASSWORD` | Key password |

If the keystore secret is missing, the workflow still builds and signs with a temporary
debug key (with a warning), which is only suitable for testing. Locally, the same
environment variables (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`)
enable release signing for `./gradlew assembleRelease`.

## Installing (sideloading)

1. Enable developer options and **USB/network debugging** on the TV/Google TV device.
2. Connect if needed: `adb connect <TV-IP>:5555`
3. Install: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
4. The app appears in the TV launcher as "Couch Browser" or under installed apps.

## Project structure

```
app/src/main/java/de/couchbrowser/tv/
  MainActivity.kt   WebView setup, navigation, toolbar, direct/pointer control, fullscreen,
                    bridge commands for players, bookmark dialogs/reorder mode, dialogs,
                    tooltips, downloads, last-page/scroll restore, app updater UI,
                    stub responses for blocked requests
  AppUpdater.kt     GitHub release check, version comparison, HTTPS APK download,
                    size/SHA-256 verification for in-app updates
  NavScript.kt      Direct mode: spatial navigation, focus outline (incl. iframe outline),
                    focus recovery, making background elements untabbable in fullscreen
  BridgeScript.kt   Player bridge injected into every frame: focus reporting, focus outline,
                    synthetic Tab/keyboard sequences, activation, seeking, play/pause,
                    timestamp queries/restore, and timed-pause undo
  ShieldScript.kt   Anti-adblock stealth: overlay hiding, neutral ad globals/APIs
  AdBlocker.kt      Filter download/cache/update, hosts fallback, engine request/cosmetic API
  AdblockEngine.kt  Thread-safe handle wrapper around the native engine
  AdblockNative.kt  JNI declarations and native library loading
  AdblockScript.kt  Per-site document-start script builder (cosmetic config + scriptlets)
  AdblockBridge.kt  Token-gated read-only JS bridge for generic class/id hide lookups
  RequestTypes.kt   WebView request type classification (Sec-Fetch-Dest/Accept/extension)
  DataUrl.kt        Decoder for adblock-rust data: redirect resources
  Bookmarks.kt      Bookmarks (SharedPreferences/JSON), default entries, undo, reordering
  HistoryStore.kt   Persistent browsing history (SharedPreferences/JSON)
  MediaSelection.kt Cross-frame stream candidate parsing/ranking and page video-state parsing
  LocalPages.kt     Home (bookmark tiles/submenu UI/undo bar), blocked, and error pages
  CursorView.kt     Draws the virtual pointer
app/src/main/assets/blocklist.txt       built-in fallback blocklist
app/src/main/assets/adblock_runtime.js  document-start cosmetic runtime (hiding, procedural actions)
app/src/main/assets/adblock_seed.zip    bundled initial filter lists/resources for first-start engine
adblock-jni/                            Rust JNI crate wrapping Brave adblock-rust (network/cosmetic/scriptlets)
scripts/build-adblock.sh                builds native libraries for Android TV ABIs
scripts/build-adblock-seed.sh           regenerates the bundled initial filter archive
app/src/main/res/                       layout, icons, theme, TV banner, launcher icons
```

## Technical notes

- Package `de.couchbrowser.tv`, `compileSdk 36`, `targetSdk 34` (Android 14 / TV 14),
  `minSdk 23`; AGP 9.7.0-alpha01 with built-in Kotlin (KGP 2.5.0), Gradle 9.9.4,
  `androidx.webkit:webkit:1.15.0` (last version supporting minSdk 23) with
  `androidx.core:core:1.18.0` pinned explicitly (newer versions require compileSdk 37
  or minSdk 24) and `com.google.guava:guava:33.8.0-android` for the Media3 transitive
  dependency. Release builds use R8 minification and resource shrinking. Gradle parallel builds,
  build cache, and configuration cache are enabled in `gradle.properties`. CI installs the
  Android NDK and Rust targets, runs the Rust engine tests, builds the native JNI libraries
  for all ABIs, then runs Kotlin unit tests (stream selection, page state, update
  verification, request types, data URLs and adblock script building), lint and the debug
  build plus Node navigation/adblock-runtime tests (`npm ci && npm run test:nav` with
  jsdom); Dependabot covers Gradle, npm and GitHub Actions with ignores for
  TV-14/minSdk-23-incompatible versions.
- The local pages (home, blocked, error) are loaded via `loadDataWithBaseURL`. Their
  buttons are `tvhome://…` links intercepted in `shouldOverrideUrlLoading` and do not
  rely on a JavaScript bridge.
- `NavScript` and `BridgeScript` are registered as document-start scripts for all
  frames (`*`) and therefore also work in cross-origin iframes of embedded
  players. `usesCleartextTraffic` is enabled so pages without TLS also work; the blocker
  and scheme blocking remain unaffected.
- The blocked-request counter is persisted in app settings as a total across sessions and
  is shown identically in the toolbar status and home-page footer.
- Ad blocking uses two layers while enabled: the native `adblock-rust` engine (`adblock-jni`)
  and the Kotlin hosts fallback. Cookie notices are covered by EasyList Cookie, AdGuard
  Cookie Notices and Brave's `brave-elc-resources`/`brave-cookie-exceptions` lists; the
  consent-manager script replacements use the same Brave `resources.json` redirect
  resources already bundled for scriptlets. Unsupported filter syntax is ignored by
  adblock-rust, including AdGuard `#%#`/`$#` scriptlets in the cookie list and
  `+js(...)` rules whose scriptlet resource is missing from `resources.json`. The engine
  is compiled from the downloaded filter lists
  (`filesDir/adblock/lists/*`, plus Brave's `resources.json` for scriptlets and redirects)
  and cached as a flatbuffer in `filesDir/adblock/engine.dat`. On a first start without
  cache, `assets/adblock_seed.zip` is unpacked into the lists directory and compiled
  before the first document request is allowed through; later starts load the cache
  directly. Request threads wait for this initial load instead of continuing with host
  fallback. The built-in `blocklist.txt`, legacy `filter_hosts.txt` and updated
  `stevenblack.hosts` remain as a fallback if the native library is unavailable. Updates
  download all list files over HTTPS (redirects validated and restricted to HTTPS),
  compile a new engine off the main thread and swap it in atomically. If some individual
  list downloads fail, the update proceeds with the remaining usable lists; if the
  resource download fails, the previous `resources.json` is reused when available. If no
  usable list or compiled engine remains, the previous engine stays active. Updates run
  fully automatically when protection is enabled
  (on start, on resume and when re-enabled) if the last successful update is
  missing/older than 24 hours, the filter-list configuration changed (for example after
  an app update with new lists) or no native engine cache exists; failed updates retry
  with increasing delays while the app runs. There is no manual update button.
- The toolbar shield button turns protection completely on or off directly: disabling
  skips network checks, removes the popup/stealth/ad-hiding document-start scripts and
  all per-host cosmetic/scriptlet scripts, stops suppressing JavaScript dialogs and
  allows popups again, and toggling reloads the current remote page so the change applies
  immediately. Re-enabling registers the scripts again and lets the next page load inject
  cosmetic rules from the active engine. The button switches between the normal shield
  and a crossed-out shield icon (instead of only dimming), and its tooltip and
  accessibility label reflect the active state.
- Network requests are checked in `shouldInterceptRequest` with the request URL, source
  URL, method and a resource type inferred from `Sec-Fetch-Dest`, `Accept` and the URL
  extension (`RequestTypes`); main-frame navigations are checked as `document` in
  `shouldOverrideUrlLoading` too. `$redirect` results are decoded from their `data:` URL and
  returned directly as a `WebResourceResponse`. For each host, a document-start script
  embeds the URL-specific cosmetic selectors, procedural actions and scriptlets returned by
  `url_cosmetic_resources` (so scriptlets do not depend on `unsafe-eval`); the runtime
  applies hide selectors and procedural filters, observes dynamic DOM changes and asks the
  native engine for generic class/id rules lazily through the bridge. `$removeparam`/URL
  rewrite results are currently not applied because WebView interception cannot rewrite
  page navigation URLs.
- The toolbar status and home stats show the blocked-request count and active rule count
  together with the blocker on/off state.
- The in-app updater queries GitHub's latest release API on startup, on demand from the
  toolbar update button or the home note, and retries failed checks after 10 minutes; it
  compares the release tag with the
  installed `versionName`, downloads the APK over HTTPS to the app cache, verifies its
  size and SHA-256 digest against the GitHub release asset metadata (`digest` field) and
  rejects insecure URLs/redirects before installing it through a `PackageInstaller`
  session (no implicit installer intent and no `FileProvider` URI sharing). Android
  requires the `REQUEST_INSTALL_PACKAGES` permission and, on Android 8+, the user's
  "install unknown apps" approval. Installation can only replace the app if the new APK
  is signed with the same key as the installed one.
- Last-page restore stores the URL and scroll position in app settings (SharedPreferences)
  and re-applies the scroll offset after the page finishes loading; a remote page cannot
  navigate to `couchbrowser.local`, and local pages are classified by host and path.
- In system fullscreen video, the virtual pointer hides after 2.5 seconds without input
  and reappears on the next D-pad/OK event. The built-in player hides the virtual pointer
  while active. `BridgeScript` also auto-hides idle player controls/overlays only when it
  detects a large playing video, using cross-frame `postMessage` media-state reports;
  `postMessage` commands are validated against the parent/top frame source. WebView remote
  debugging is enabled only in debuggable builds.
- Security hardening: remote pages cannot navigate to the internal `couchbrowser.local`
  host (so they cannot impersonate local pages or trigger `tvhome://` actions); update
  downloads and redirects are restricted to HTTPS and verified against the SHA-256 digest
  from the GitHub release API. WebView file/content access is disabled, permission requests
  other than protected media/EME are denied, SSL errors cancel
  the connection, non-HTTP(S) schemes are blocked, and popups are blocked while the
  shield is enabled. With the shield off, popups are routed through a temporary hidden
  helper WebView that only extracts `http(s)` target URLs; it has JavaScript, file/content
  access, mixed content and caching disabled, exposes no JavaScript bridge and is destroyed
  after opening the target or after 60 seconds. The only JavaScript
  bridge exposed to web pages is `AdblockBridge`: it has a random per-process name, is
  token-gated, has input size limits and only returns matching cosmetic selectors for
  class/id names passed by the page's document-start runtime; it exposes no browser or
  native capabilities.
- Anti-adblock and player detection logic is intentionally generic (no site- or
  domain-specific rules).
- While enabled, popup blocking is strict: pages that use `window.open` for legitimate
  purposes (e.g. OAuth login or player themes) may not work until the shield is turned
  off.
- Server-side stitched ads (SSAI) inside HLS/DASH streams and ads baked into video frames
  cannot be blocked by a page-level blocker; cosmetic/scriptlet filtering and `$removeparam`
  need a WebView-supported injection/rewrite path and may be less complete than a
  DNS-level blocker on sites that actively detect or obfuscate ads.
- Built-in player: stream URLs are collected from WebView media requests (manifests and
  containers; HLS/DASH segments and init fragments are skipped and manifests are protected
  from eviction) and via a `BridgeScript` message query across all frames. That query
  inspects `<video>`/`<audio>` elements including open shadow roots, plus player config
  attributes, inline scripts and resource entries for HLS/DASH manifest URLs (for example
  when a player keeps its real stream in an MSE/blob element but exposes the manifest in
  its configuration), including frame path, selected iframe URL, duration, load/error
  state, visibility and dimensions. Extracted manifest URLs are bounded and only HTTP(S)
  URLs are accepted. `MediaSelection` deduplicates and ranks the merged candidates so
  streams from the currently selected iframe win, placeholder clips are filtered out when
  a real candidate exists, HLS child playlists are collapsed under their master playlist
  in the same directory, and unloaded/stub/short clips (excluding detected livestreams)
  are pushed down; a picker dialog lists all remaining candidates when more
  than one exists and shows the same video/page title that the built-in player uses.
  Media3/ExoPlayer plays the choice with WebView cookies, User-Agent and Referer headers. Playback position and play/pause state are queried from all frames via
  `BridgeScript` and returned with `setTime`; finished/ended page videos restart from the
  beginning. Pending opens (including the picker dialog) are tied to a navigation
  generation and canceled on page changes/background, with page playback restored on
  cancel/error. Color buttons are handled in the Activity's `dispatchKeyEvent`.
- Direct and pointer control replace native focus navigation within web pages. Players
  that rely entirely on custom mouse/touch input and offer no keyboard navigation can
  still be controlled in pointer mode (yellow button). DRM-protected content depends on the
  device's WebView/codec support. There are no tabs, no voice control, no file upload,
  and no incognito mode.
- Build, unit/navigation tests and lint as well as test runs on an Android TV device were
  verified: loading pages, direct and pointer control, built-in player and controls
  (livestream detection with 1× speed, live UI, buffering/retry, vertical seekbar focus and
  Up/Down hide),
  cross-frame stream picker with selected-iframe recommendation and stub/short-clip
  deprioritization, timestamp transfer in both directions, speed retention,
  menu/list scrolling and scoped
  navigation, bookmark submenu, D-pad reorder mode, delete/undo, last-page and scroll
  restore, pointer auto-hide, idle "Copy Embed" hiding only for playing video (including
  cross-frame), SHA-256 updater flow, color buttons, and address editing. Other sites,
  devices, and emulators were not tested individually.
