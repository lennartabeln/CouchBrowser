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
  - **iframes and embedded players**: iframes are separate focus targets and get a
    visible outline; OK taps the center of the iframe. If the focused element is removed
    or becomes invisible (e.g. a "Play" button replaced by the player iframe), focus
    recovery automatically selects the replacement element in the same position. If the
    activated iframe or video is large (at least 15 % of the window area), the app
    automatically switches to page fullscreen (CSS full screen size, including an
    `allowfullscreen` addition for iframes), so headers, menus, and page margins
    disappear. The green color button or Back exits page fullscreen.
  - **Page fullscreen without a permanent cursor**: In direct mode, no virtual pointer is
    shown. Instead, a generic bridge injected into all frames (`BridgeScript`) controls
    the embedded player:
    - **Focus in the control bar** (bottom quarter): arrow keys move between controls
      like Tab (forward with Right/Down, backward with Left/Up), OK activates the focused
      element.
    - **Open menu/dropdown**: Up/Down changes entries; the player scrolls the list along.
      Left/Right switches between categories or submenus, OK selects the entry, Back
      closes the menu first.
    - **No control focused** (e.g. right after entering fullscreen): Left/Right seeks
      ±10 seconds, Up/Down moves focus into the controls, OK toggles play/pause.
      Channel +/− or Page Up/Down seeks ±30 seconds.
    - **Timeline slider focused**: Left/Right seeks ±10 seconds, Up/Down changes the
      control.
    - The focus outline is visible only during keyboard navigation; there is no
      permanently visible mouse pointer in direct mode. The bridge uses only generic
      focus, keyboard, and click mechanisms, not site- or player-specific selectors.
  - **Remote control color buttons**: Red = open/close toolbar, Green = page fullscreen
    on/off, Yellow = reload (F5), Blue = direct/pointer mode.
  - **Pointer mode**: toggle via the toolbar or the blue color button; the D-pad moves a
    virtual pointer, OK taps at the pointer position, scrolling happens at the top/bottom
    screen edge. Scrolling prefers a scrollable element under the pointer (open menus,
    popups, lists) and falls back to the page only when there is none. The pointer can be
    moved all the way to every screen edge; edge scrolling does not stop the pointer from
    reaching the top or bottom. There is no floating burger menu icon on web pages; open
    the toolbar with the Menu button, the red color button, or via the toolbar toggle. In
    fullscreen video/page fullscreen, the pointer auto-hides after about 2.5 seconds of
    inactivity and reappears on the next D-pad/OK input.
- **A/V sync (audio lead)**: The sync icon in the toolbar adjusts the lead of the second
  audio path during fast playback between 0 and 3000 ms (steps ±20/±100/±500 ms, default
  200 ms, saved in app settings). Changes apply immediately and are smoothed over a few
  seconds via gentle adjustment of the mirror rate (max ±3.5 %, pitch-neutral); large
  deviations are corrected with a one-time seek. Increase if audio lags behind video;
  decrease if it arrives too early. If the mirror stalls while seeking, at a buffer gap,
  or while loading, the original audio takes over immediately and the mirror is faded back
  in afterwards – there are no silent phases.
- **Optimized fast playback (e.g. 2×)**: A generic script (`VideoBoostScript`) monitors
  video elements from 1.2× playback speed. On weak TV devices, the WebView video path can
  enter a state with massive frame drops and collapsing speed. When switching speeds, the
  script starts a silent black mini decoder for about 2 seconds (8×8 px, embedded 2.6 KB
  MP4, no network access) and delays the speed change by at most ~0.7 seconds; afterwards
  playback runs at full speed again with significantly fewer dropped frames. If the drop
  rate stays high, the process is repeated automatically up to two times.
- **Ad & tracking blocker**: domain/hosts-based in `shouldInterceptRequest` and
  `shouldOverrideUrlLoading`; built-in list plus downloadable hosts list (AdAway, fallback
  StevenBlack), can be toggled on/off. Blocked scripts, stylesheets, images, and iframes
  receive inconspicuous stub responses (HTTP 200, CORS headers, empty script, transparent
  GIF) so pages do not hang on failed requests.
- **Anti-adblock protection (stealth)**: an injected script hides typical ad/bait elements
  and overlay notices ("adblocker detected / not allowed") without modifying the rest of
  the page, and provides neutral responses for typical ad globals and APIs used by
  detectors (`adsbygoogle`, `canRunAds`, `google.ima`, `window.open` return values,
  unchanged `getComputedStyle` values). Generic, with no reference to individual domains.
- **Popup blocker**: `window.open` is disabled via a document-start script,
  `target=_blank` is redirected to the same window, `setSupportMultipleWindows(false)`,
  `onCreateWindow` returns `false`; `alert`/`confirm`/`prompt`/`beforeunload` dialogs are
  suppressed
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
  the home note) downloads the release APK over HTTPS, verifies its SHA-256 digest and
  size, and hands it to Android's package installer (including the "install unknown apps"
  permission flow on Android 8+). Automatic checks can be disabled in the update dialog;
  release notes are shown formatted in the dialog.
- **Toolbar**: left group = Back, Forward, Reload, Home, direct/pointer mode switch;
  address/search field; right group = bookmark, protection dialog, A/V sync, app update,
  Close. When focused, a tooltip below the toolbar shows the button's function.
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
| D-pad | In direct mode: move focus to the next element in the arrow direction; in page fullscreen see above (control bar, menu, seeking). In pointer mode: move the pointer. In bookmark move mode: reposition the selected bookmark |
| OK / Enter | Activate or tap the focused element; in page fullscreen without focus, play/pause; in menus, select entry; in the toolbar, edit the address field. On the home page, hold OK on a bookmark tile to open its submenu; in move mode, save the new order |
| Back | Cancel bookmark move mode → exit system fullscreen → cancel address editing → close toolbar → close open player menu → exit page fullscreen → page back → exit app |
| Menu or Search button | Open/close toolbar |
| Red color button | Open/close toolbar |
| Green color button | Page fullscreen on/off (focused iframe/video fills the screen) |
| Yellow color button | Reload page (F5/Reload; closes the toolbar) |
| Blue color button | Toggle direct/pointer mode |
| Channel +/− or Page Up/Down | Scroll page by page in direct mode; seek ±30 seconds in page fullscreen |

In the toolbar, the D-pad navigates normally between buttons. In view mode, the address
field is only a focus target: OK starts editing, clears the field, and opens the on-screen
keyboard; the Go button (or Enter) loads the address or starts the search. `Back` cancels
editing and shows the real page address again; pressing `Back` again closes the toolbar.
There is no floating menu icon on web pages anymore.

## Building

Requirements: JDK 17, Android SDK with platform 36 and build tools (Android Studio or
Command Line Tools). On this machine it was built with Homebrew JDK 17:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
./gradlew assembleDebug
# optional: ./gradlew lintDebug
```

The finished debug APK is located at `app/build/outputs/apk/debug/app-debug.apk`
(already built and additionally placed as `CouchBrowser-debug.apk` in the project folder).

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
updater always reads the latest release from
`https://api.github.com/repos/lennartabeln/CouchBrowser/releases/latest` and prefers the
`CouchBrowser.apk` asset.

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
                    focus recovery, page fullscreen (CSS), hiding background tabs
  BridgeScript.kt   Player bridge injected into every frame: focus reporting, focus outline,
                    synthetic Tab/keyboard sequences, activation, seeking, play/pause
  ShieldScript.kt   Anti-adblock stealth: overlay hiding, neutral ad globals/APIs
  VideoBoostScript.kt  Playback optimizer for fast playback (mini decoder kick)
  AdBlocker.kt      Hosts/domain parser, blocking logic, filter update from the network
  Bookmarks.kt      Bookmarks (SharedPreferences/JSON), default entries, undo, reordering
  LocalPages.kt     Home (bookmark tiles/submenu UI/undo bar), blocked, and error pages
  CursorView.kt     Draws the virtual pointer
app/src/main/assets/blocklist.txt   built-in blocklist
app/src/main/res/                    layout, icons, theme, TV banner, launcher icons
```

## Technical notes

- Package `de.couchbrowser.tv`, `compileSdk 36`, `targetSdk 34` (Android 14 / TV 14),
  `minSdk 23`; AGP 9.5.3 with built-in Kotlin (KGP 2.2.10), Gradle 9.7.1,
  `androidx.webkit:webkit:1.15.0` (last version supporting minSdk 23) with
  `androidx.core:core:1.18.0` pinned explicitly (newer versions require compileSdk 37
  or minSdk 24). Release builds use R8 minification and resource shrinking. Gradle parallel builds,
  build cache, and configuration cache are enabled in `gradle.properties`.
- The local pages (home, blocked, error) are loaded via `loadDataWithBaseURL`. Their
  buttons are `tvhome://…` links intercepted in `shouldOverrideUrlLoading` – there is no
  `addJavascriptInterface` bridge.
- `NavScript`, `BridgeScript`, and `VideoBoostScript` are registered as document-start
  scripts for all frames (`*`) and therefore also work in cross-origin iframes of embedded
  players. `usesCleartextTraffic` is enabled so pages without TLS also work; the blocker,
  popup blocking, and scheme blocking remain unaffected.
- `VideoBoostScript` is a device-independent pipeline optimization for fast playback:
  On weak Android TV boxes (MediaTek decoder + Mali GPU under WebView/Chromium), the video
  path drops a large share of frames at 2× while audio continues at 2× (picture and sound
  become asynchronous). The script only observes `<video>` elements (wrapper around the
  `playbackRate` setter, `ratechange`/`playing`, and the drop rate via
  `getVideoPlaybackQuality`) and needs neither network nor site knowledge. The embedded
  black 2-second clip (320×180, 15 fps, H.264 Baseline, approx. 2.6 KB) is played as a
  data URI and shows a tiny opaque 8×8 block at the top left; only a genuinely rendered,
  opaque second decoder triggers reconfiguration of the video path. On an affected device,
  the drop rate fell from 27–47 % to 6–8 % and the effective playback speed rose from
  1.1–1.9× to 2.00×. During normal playback (≤ 1.2×), the script remains fully inactive.
- A/V sync at 2×: On Android, Chromium/WebView uses the Java `AudioTrackOutputStream`, whose
  delay only consists of `getPlaybackHeadPosition` (app buffer); HAL/HDMI-eARC latency
  (here approx. 150 ms) is not accounted for. Video therefore visibly runs ahead of audible
  audio at 2×. ExoPlayer-based apps (SmartTube, XtraPlus) compensate for this via
  `AudioTrack.getTimestamp()`/`getPlaybackHeadPosition` + latency; SmartTube additionally
  offers "Audio delay" and "Audio sync fix". WebView provides no such API. As a
  compensation, for MSE streams with their own audio SourceBuffer, `VideoBoostScript`
  mirrors the audio into a hidden second audio element that runs muted in parallel
  (keeping decoder/WSOLA warm), and when switching to >1.2× it is positioned ahead by
  `rate × lead` (default 0.20 s: 150 ms output latency plus measured residual offset) and
  made audible; the original audio is muted via a WebAudio gain of 0. A pure audio element
  stalls at gaps in the MSE audio SourceBuffer (unlike the video element, which continues
  via the video track); therefore the script detects stalled mirrors, unbuffered target
  positions, and seek operations and immediately switches back to the original audio until
  the mirror is buffered again and can be handed over. Small gaps are skipped. If the
  mirror fails or the source changes, the original audio remains audible. DRM content and
  streams without a separate audio SourceBuffer remain unchanged.
- The filter update button in the protection dialog downloads `adaway.org/hosts.txt`
  (fallback: `StevenBlack/hosts`) over HTTPS only (redirects are validated and must stay
  HTTPS) and stores the validated rules in `filesDir/filter_hosts.txt`. The
  same update runs automatically in the background at app start when protection is enabled
  and the last successful update is missing or older than 24 hours. The built-in list always
  remains active while protection is enabled.
- The in-app updater queries GitHub's latest release API on startup, on demand from the
  toolbar update button or the home note, and retries failed checks after 10 minutes
  (automatic checks can be disabled in the dialog); it compares the release tag with the
  installed `versionName`, downloads the
  APK over HTTPS to the app cache, verifies its size and SHA-256 digest against the GitHub
  release asset metadata (`digest` field) and rejects insecure URLs/redirects before
  installing it through a `PackageInstaller` session (no implicit installer intent and no
  `FileProvider` URI sharing). Android requires the `REQUEST_INSTALL_PACKAGES`
  permission and, on Android 8+, the user's "install unknown apps" approval. Installation
  can only replace the app if the new APK is signed with the same key as the installed
  one.
- Last-page restore stores the URL and scroll position in app settings (SharedPreferences)
  and re-applies the scroll offset after the page finishes loading; a remote page cannot
  navigate to `couchbrowser.local`, and local pages are classified by host and path.
- In fullscreen video/page fullscreen, the virtual pointer hides after 2.5 seconds without
  input and reappears on the next D-pad/OK event. `BridgeScript` also auto-hides idle
  player controls/overlays only when it detects a large playing video, using cross-frame
  `postMessage` media-state reports; `postMessage` commands are validated against the
  parent/top frame source. WebView remote debugging is enabled only in debuggable builds.
- Security hardening: remote pages cannot navigate to the internal `couchbrowser.local`
  host (so they cannot impersonate local pages or trigger `tvhome://` actions); update
  downloads and redirects are restricted to HTTPS and verified against the SHA-256 digest
  from the GitHub release API. WebView file/content access is disabled, SSL errors cancel
  the connection, non-HTTP(S) schemes and popups are blocked, and no JavaScript bridge is
  exposed to web pages.
- Anti-adblock and player detection logic is intentionally generic (no site- or
  domain-specific rules).
- Popup blocking is strict: pages that use `window.open` for legitimate purposes (e.g.
  OAuth login or player themes) may not work as a result.
- Page fullscreen is purely a CSS presentation in the WebView (not system fullscreen): the
  focused iframe/video or the largest visible iframe/video is pinned to the viewport size;
  the toolbar remains reachable via the Menu/Red button. Color buttons are handled in the
  Activity's `dispatchKeyEvent`.
- Direct and pointer control replace native focus navigation within web pages. The player
  bridge in page fullscreen is a heuristic: it uses focus, Tab-like steps, and synthetic
  arrow/Escape keys for menus. Players that rely entirely on custom mouse/touch input and
  offer no keyboard navigation can still be controlled in pointer mode (blue button).
  DRM-protected content depends on the device's WebView/codec support. There are no tabs,
  no voice control, no file upload, and no incognito mode.
- Build and lint (0 errors, 0 warnings) as well as test runs on an Android TV device were
  verified: loading pages, direct and pointer control, page fullscreen and player controls,
  menu/list scrolling and scoped navigation, bookmark submenu, D-pad reorder mode,
  delete/undo, last-page and scroll restore, pointer auto-hide, idle "Copy Embed" hiding
  only for playing video (including cross-frame), SHA-256 updater flow, color buttons,
  address editing, and fast-playback optimization. Other sites, devices, and emulators
  were not tested individually.
