# Couch Browser – Webbrowser für Android TV / Google TV

Ein schlanker Vollbild-Webbrowser für **Android TV 14 / Google TV 14** auf Basis von
Android WebView. Die App ist ein **allgemeiner Browser**: Sie enthält keine Links,
Lesezeichen oder Sonderanpassungen für einzelne Webseiten. Öffne nur Webseiten, für die du
eine Nutzungsberechtigung hast.

## Funktionen

- **WebView mit Medien-Support**: JavaScript, DOM- und Database-Storage, Cookies
  (auch Third-Party), Autoplay ohne Gestenzwang, Mixed Content, Hardwarebeschleunigung
- **System-Vollbild für Videos**: `onShowCustomView`/`onHideCustomView` mit eigenem
  Fullscreen-Container und Widevine-/EME-Freigabe (`RESOURCE_PROTECTED_MEDIA_ID`) für
  DRM-geschützte Inhalte. Dort bleibt der virtuelle Zeiger aktiv.
- **Direktsteuerung mit dem Steuerkreuz (Standard)**: Ein injiziertes Spatial-Navigation-
  Skript springt von Element zu Element (Links, Buttons, Eingaben, Videos, iframes),
  markiert das Ziel mit einem Fokus-Rahmen und aktiviert es mit OK per echtem Tap.
  - **iframes und eingebettete Player**: iframes sind eigene Fokusziele und bekommen einen
    sichtbaren Rahmen; OK tippt in die Mitte des iframes. Wird das fokussierte Element
    entfernt oder unsichtbar (z. B. ein „Abspielen“-Button, der durch den Player-iframe
    ersetzt wird), übernimmt die Fokus-Rettung automatisch das Ersatz-Element an derselben
    Stelle. Ist das aktivierte iframe oder Video groß (mindestens 15 % der Fensterfläche),
    schaltet die App automatisch in ein Seiten-Vollbild (per CSS auf die volle
    Bildschirmgröße, inkl. `allowfullscreen`-Ergänzung für iframes), sodass Kopfzeilen,
    Menüs und Ränder der Seite verschwinden. Grüne Farbtaste oder Zurück beendet das
    Seiten-Vollbild.
  - **Seiten-Vollbild ohne Dauercursor**: Im Direkt-Modus wird kein virtueller Zeiger
    eingeblendet. Stattdessen steuert eine generische, in alle Frames injizierte Brücke
    (`BridgeScript`) die Bedienung des eingebetteten Players:
    - **Fokus in der Bedienleiste** (unteres Viertel): Pfeiltasten wandern Tab-ähnlich
      von Bedienelement zu Bedienelement (vorwärts mit Rechts/Unten, rückwärts mit
      Links/Hoch), OK aktiviert das fokussierte Element.
    - **Offenes Menü/Dropdown**: Hoch/Runter wechselt die Einträge; der Player scrollt
      die Liste dabei selbst mit. Links/Rechts wechselt zwischen Kategorien bzw.
      Untermenüs, OK wählt den Eintrag, Zurück schließt zuerst das Menü.
    - **Kein Bedienelement fokussiert** (z. B. direkt nach dem Vollbild): Links/Rechts
      spult ±10 Sekunden, Hoch/Unten holt den Fokus in die Bedienelemente, OK schaltet
      Play/Pause. Kanal +/− bzw. Bild auf/ab spult ±30 Sekunden.
    - **Zeitleisten-Slider fokussiert**: Links/Rechts spult ±10 Sekunden, Hoch/Unten
      wechselt das Bedienelement.
    - Der Fokusrahmen ist nur bei der Tastatur-Navigation sichtbar; ein dauerhaft
      sichtbarer Mauszeiger existiert im Direkt-Modus nicht. Die Brücke nutzt nur
      generische Fokus-, Tastatur- und Klick-Mechanismen, keine Seiten- oder
      Player-spezifischen Selektoren.
  - **Farbtasten der Fernbedienung**: Rot = Werkzeugleiste öffnen/schließen,
    Grün = Seiten-Vollbild an/aus, Gelb = Neu laden (F5/Reload), Blau = Direkt-/Zeiger-Modus.
  - **Zeiger-Modus**: über die Werkzeugleiste oder die blaue Farbtaste umschaltbar; dort
    bewegt das Steuerkreuz einen virtuellen Zeiger, OK tippt an der Zeigerposition,
    Scrollen am oberen/unteren Bildschirmrand. Im Zeiger-Modus bleibt der Zeiger auch
    im Seiten-Vollbild sichtbar, sodass sich die Player-Bedienung alternativ per
    Zeiger antippen lässt.
- **A/V-Synchronität (Ton-Vorlauf)**: Über das Sync-Symbol in der Werkzeugleiste lässt sich
  der Vorlauf des zweiten Audiopfads bei schneller Wiedergabe zwischen 0 und 3000 ms
  einstellen (Schritte ±20/±100/±500 ms, Standard 200 ms, gespeichert in den
  App-Einstellungen). Die Änderung wirkt sofort und wird über eine sanfte Regelung der
  Spiegel-Rate (max. ±3,5 %, pitch-neutral) innerhalb weniger Sekunden ausgeglichen; bei
  großen Abweichungen wird einmalig gesprungen. Erhöhen, wenn der Ton hinter dem Bild
  herläuft; verringern, wenn er zu früh kommt. Stockt der Spiegel beim Spulen, an einer
  Pufferlücke oder beim Nachladen, übernimmt automatisch sofort der Originalton und der
  Spiegel wird danach wieder eingeblendet – es entstehen keine stummen Phasen.
- **Optimierte schnelle Wiedergabe (z. B. 2×)**: Ein generisches Skript (`VideoBoostScript`)
  beobachtet Videoelemente ab 1,2× Wiedergabegeschwindigkeit. Auf schwachen TV-Geräten kann
  der WebView-Videopfad dabei in einen Zustand mit massiven Frame-Verwürfen und einbrechender
  Geschwindigkeit geraten. Beim Umschalten startet das Skript für rund 2 Sekunden einen
  stummen, schwarzen Mini-Decoder (8×8 px, eingebettetes 2,6-KB-MP4, keine Netzwerkzugriffe)
  und stellt den Geschwindigkeitswechsel dafür um maximal ~0,7 Sekunden zurück; danach läuft
  die Wiedergabe wieder mit voller Geschwindigkeit und deutlich weniger verworfenen Frames.
  Bleibt die Verwurfsquote hoch, wird der Vorgang automatisch bis zu zweimal wiederholt.
- **Werbe- & Tracking-Blocker**: domain-/hosts-basiert in `shouldInterceptRequest` und
  `shouldOverrideUrlLoading`; eingebaute Liste + herunterladbare Hosts-Liste
  (AdAway, Fallback StevenBlack), ein-/ausschaltbar. Blockierte Skripte, Stylesheets,
  Bilder und iframes werden mit unauffälligen Ersatzantworten (HTTP 200, CORS-Header,
  leeres Skript, transparentes GIF) beantwortet, damit Seiten nicht an fehlgeschlagenen
  Requests hängen bleiben.
- **Anti-Adblock-Schutz (Stealth)**: injiziertes Skript blendet typische Werbe-/Bait-
  Elemente und Overlay-Hinweise („Adblocker erkannt / nicht erlaubt“) aus, ohne den Rest
  der Seite zu verändern, und stellt für Detektoren typische Werbe-Globals und APIs
  (`adsbygoogle`, `canRunAds`, `google.ima`, `window.open`-Rückgaben, unveränderte
  `getComputedStyle`-Werte) neutral bereit. Generisch, ohne Bezug auf einzelne Domains.
- **Popup-Blocker**: `window.open` wird per Document-Start-Script lahmgelegt,
  `target=_blank` auf das gleiche Fenster umgebogen, `setSupportMultipleWindows(false)`,
  `onCreateWindow` liefert `false`; `alert`/`confirm`/`prompt`/`beforeunload`-Dialoge
  werden unterdrückt
- **Schutz vor Fremd-Apps**: `intent://`, `market://`, `tel:`, `whatsapp://` usw. werden
  blockiert; nur `http(s)` und interne Web-Schemes dürfen passieren
- **Werkzeugleiste**: Zurück, Vorwärts, Neu laden, Startseite, Adress-/Suchfeld,
  Lesezeichen, Schutz-Dialog, A/V-Synchronität, Umschaltung Direkt-/Zeigersteuerung,
  Schließen; beim Fokussieren erscheint unter der Leiste ein Tooltip mit der Funktion
  der Schaltfläche.
- **Startseite** mit Lesezeichen-Kacheln (ARD Mediathek, ZDFmediathek, YouTube, Netflix,
  Prime Video, Disney+ als Beispiel-Vorbelegung, jederzeit löschbar)
- **Suche** über DuckDuckGo (HTML-Variante) bei Eingaben, die keine URL sind
- **Downloads** über den Android-`DownloadManager`
- Vollbild, Landscape, Keep-Screen-On, TV-Banner und Leanback-Launcher-Eintrag

## Steuerung

| Taste | Funktion |
|---|---|
| Steuerkreuz | Im Direkt-Modus: Fokus zum nächsten Element in Pfeilrichtung bewegen; im Seiten-Vollbild siehe oben (Bedienleiste, Menü, Spulen). Im Zeiger-Modus: Zeiger bewegen |
| OK / Enter | Fokussiertes Element aktivieren bzw. antippen; im Seiten-Vollbild ohne Fokus Play/Pause, in Menüs Eintrag wählen; in der Werkzeugleiste Adressfeld bearbeiten |
| Zurück | System-Vollbild beenden → Adressbearbeitung abbrechen → Werkzeugleiste schließen → offenes Player-Menü schließen → Seiten-Vollbild beenden → Seite zurück → App beenden |
| Menü- oder Such-Taste | Werkzeugleiste öffnen/schließen |
| Rote Farbtaste | Werkzeugleiste öffnen/schließen |
| Grüne Farbtaste | Seiten-Vollbild an/aus (fokussiertes iframe/Video bildschirmfüllend) |
| Gelbe Farbtaste | Seite neu laden (F5/Reload; schließt die Werkzeugleiste) |
| Blaue Farbtaste | Direkt-/Zeiger-Modus umschalten |
| Kanal +/− bzw. Bild auf/ab | Im Direkt-Modus seitenweise scrollen; im Seiten-Vollbild ±30 Sekunden spulen |

In der Werkzeugleiste navigiert das Steuerkreuz normal zwischen den Buttons. Das
Adressfeld ist im Ansichtsmodus nur ein Fokusziel: Erst OK startet die Bearbeitung,
leert das Feld und öffnet die Bildschirmtastatur; die Go-Taste (oder Enter) lädt die
Adresse bzw. startet die Suche. `Zurück` bricht die Bearbeitung ab und zeigt wieder die
echte Seitenadresse; erneut `Zurück` schließt die Leiste. Ein schwebendes Menü-Symbol
auf Webseiten gibt es nicht mehr.

## Bauen

Voraussetzungen: JDK 17, Android SDK mit Plattform 35 und Build-Tools (Android Studio
oder Command Line Tools). Auf diesem Rechner wurde mit dem Homebrew-JDK 17 gebaut:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
./gradlew assembleDebug
# optional: ./gradlew lintDebug
```

Das fertige Debug-APK liegt unter `app/build/outputs/apk/debug/app-debug.apk`
(bereits gebaut und zusätzlich als `CouchBrowser-debug.apk` im Projektordner abgelegt).

## Installieren (Sideloading)

1. Auf dem TV/Google-TV-Gerät die Entwickleroptionen und **USB-/Netzwerk-Debugging**
   aktivieren.
2. Bei Bedarf verbinden: `adb connect <IP-des-TV>:5555`
3. Installieren: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
4. Die App erscheint im TV-Launcher unter „Couch Browser“ bzw. in den installierten Apps.

## Projektstruktur

```
app/src/main/java/de/couchbrowser/tv/
  MainActivity.kt   WebView-Setup, Navigation, Toolbar, Direkt-/Zeigersteuerung, Vollbild,
                    Brücken-Befehle für Player, Dialoge, Tooltips, Downloads,
                    Ersatzantworten für blockierte Requests
  NavScript.kt      Direkt-Modus: Spatial-Navigation, Fokus-Rahmen (inkl. iframe-Rahmen),
                    Fokus-Rettung, Seiten-Vollbild (CSS), Ausblenden der Hintergrund-Tabs
  BridgeScript.kt   In jedem Frame injizierte Player-Brücke: Fokusmeldung, Fokusrahmen,
                    synthetische Tab-/Tastaturfolgen, Aktivieren, Spulen, Play/Pause
  ShieldScript.kt   Anti-Adblock-Stealth: Overlay-Ausblendung, neutrale Werbe-Globals/APIs
  VideoBoostScript.kt  Wiedergabe-Optimierer für schnelle Wiedergabe (Mini-Decoder-Kick)
  AdBlocker.kt      Hosts-/Domain-Parser, Sperrlogik, Filter-Update aus dem Netz
  Bookmarks.kt      Lesezeichen (SharedPreferences/JSON) inkl. Beispiel-Vorbelegung
  LocalPages.kt     Startseite, Blockiert- und Fehlerseite als lokales HTML
  CursorView.kt     Zeichnet den virtuellen Zeiger
app/src/main/assets/blocklist.txt   eingebaute Sperrliste
app/src/main/res/                    Layout, Icons, Theme, TV-Banner, Launcher-Icons
```

## Technische Hinweise

- Paket `de.couchbrowser.tv`, `compileSdk 35`, `targetSdk 34` (Android 14 / TV 14),
  `minSdk 23`; AGP 8.7.3, Kotlin 2.0.21, Gradle 8.9, `androidx.webkit:webkit:1.12.1`
- Die lokalen Seiten (Start, Blockiert, Fehler) werden per `loadDataWithBaseURL`
  geladen. Ihre Buttons sind `tvhome://…`-Links, die in `shouldOverrideUrlLoading`
  abgefangen werden – es gibt keine `addJavascriptInterface`-Bridge.
- `NavScript`, `BridgeScript` und `VideoBoostScript` werden als Document-Start-Skripte für
  alle Frames (`*`) registriert und funktionieren deshalb auch in cross-origin iframes
  eingebetteter Player. `usesCleartextTraffic` ist aktiv, damit auch Seiten ohne TLS
  funktionieren; Blocker, Popup-Blocking und Schema-Sperre bleiben davon unberührt.
- `VideoBoostScript` ist eine geräteunabhängige Leitungsoptimierung für schnelle Wiedergabe:
  Auf schwachen Android-TV-Boxen (MediaTek-Decoder + Mali-GPU unter WebView/Chromium) verwirft
  der Videopfad bei 2× einen Großteil der Frames, während der Ton mit 2× weiterläuft (Bild und
  Ton werden asynchron). Das Skript beobachtet ausschließlich `<video>`-Elemente (Wrapper um
  den `playbackRate`-Setter, `ratechange`/`playing` sowie die Verwurfsquote über
  `getVideoPlaybackQuality`) und benötigt weder Netzwerk noch Seitenwissen. Der eingebettete
  schwarze 2-Sekunden-Clip (320×180, 15 fps, H.264 Baseline, ca. 2,6 KB) wird als Data-URI
  abgespielt und zeigt dabei einen winzigen, opaken 8×8-Block oben links; nur ein
  tatsächlich gerenderter, opaker Zweit-Decoder löst die Neu-Konfiguration des Videopfads aus.
  Auf einem betroffenen Gerät sank die Verwurfsquote von 27–47 % auf 6–8 % und die effektive
  Wiedergabegeschwindigkeit stieg von 1,1–1,9× auf 2,00×. Bei normaler Wiedergabe (≤ 1,2×)
  bleibt das Skript vollständig inaktiv.
- A/V-Sync bei 2×: Chromium/WebView nutzt auf Android den Java-`AudioTrackOutputStream`, dessen
  Delay nur aus `getPlaybackHeadPosition` (App-Puffer) besteht; die HAL-/HDMI-eARC-Latenz
  (hier ca. 150 ms) wird nicht verrechnet. Das Bild läuft dem hörbaren Ton daher bei 2× hörbar
  voraus. ExoPlayer-basierte Apps (SmartTube, XtraPlus) gleichen das über
  `AudioTrack.getTimestamp()`/`getPlaybackHeadPosition` + Latenz aus; SmartTube bietet dafür
  zusätzlich „Audio delay“ und „Audio sync fix“. WebView stellt keine solche API bereit. Als
  Ausgleich spiegelt `VideoBoostScript` bei MSE-Streams mit eigenem Audio-SourceBuffer das Audio
  in ein verstecktes zweites Audio-Element, das stumm mitläuft (Decoder/WSOLA bleiben warm) und
  beim Umschalten auf >1,2× um `Rate × Vorlauf` (Standard 0,20 s: 150 ms Ausgabe-Latenz plus
  gemessener Restversatz) voraus positioniert und hörbar geschaltet wird; der Original-Ton liegt
  dabei auf einem WebAudio-Gain von 0. Ein reines Audio-Element bleibt an Pufferlücken des
  MSE-Audio-SourceBuffers (anders als das Video-Element, das über die Videospur weiterläuft)
  hängen; deshalb erkennt das Skript stockende Spiegel, nicht gepufferte Zielstellen und
  Suchvorgänge (Spulen) und schaltet sofort auf das Originalaudio zurück, bis der Spiegel wieder
  sauber gepuffert ist und übernommen werden kann. Kleine Lücken werden dabei übersprungen.
  Fällt der Spiegel aus oder wechselt die Quelle, bleibt das Originalaudio hörbar. DRM-Inhalte
  und Streams ohne separaten Audio-SourceBuffer bleiben unverändert.
- Der Filter-Update-Knopf im Schutz-Dialog lädt `adaway.org/hosts.txt`
  (Fallback: `StevenBlack/hosts`) und speichert die Regeln in `filesDir/filter_hosts.txt`.
  Die eingebaute Liste bleibt immer aktiv, solange der Schutz eingeschaltet ist.
- Anti-Adblock- und Player-Erkennungslogik sind bewusst generisch (keine seiten- oder
  domain-spezifischen Regeln).
- Popup-Blocking ist streng: Seiten, die `window.open` für legitime Zwecke
  (z. B. OAuth-Login oder Player-Themes) einsetzen, funktionieren damit ggf. nicht.
- Seiten-Vollbild ist eine reine CSS-Darstellung in der WebView (kein System-Vollbild):
  Das fokussierte iframe/Video bzw. das größte sichtbare iframe/Video wird auf die
  Viewport-Größe fixiert; die Werkzeugleiste bleibt über die Menü-/rote Farbtaste
  erreichbar. Die Farbtasten werden in `dispatchKeyEvent` der Activity ausgewertet.
- Direkt- und Zeigersteuerung ersetzen die native Fokus-Navigation innerhalb von Webseiten.
  Die Player-Brücke im Seiten-Vollbild ist eine Heuristik: Sie nutzt Fokus, Tab-ähnliche
  Schritte sowie synthetische Pfeil-/Escape-Tasten für Menüs. Player, die komplett auf
  eigene Maus-/Touch-Eingaben setzen und keine Tastatur-Navigation anbieten, lassen sich
  weiterhin im Zeiger-Modus (blaue Farbtaste) bedienen. DRM-geschützte Inhalte hängen
  vom WebView-/Codec-Support des Geräts ab. Es gibt keine Tabs, keine Sprachsteuerung,
  keinen Datei-Upload und keinen Inkognito-Modus.
- Geprüft wurden Build und Lint (0 Fehler, 0 Warnungen) sowie Testläufe auf einem Android-TV-Gerät:
  Laden einer Seite, Fokussierung des Abspielen-Buttons, automatische Fokus-Rettung auf den
  eingebetteten Player-iframe, Seiten-Vollbild per OK, Fokus-Navigation durch die
  Player-Bedienung, Play/Pause, Spulen mit und ohne Fokus, Öffnen und Navigieren eines
  Player-Einstellungsmenüs (inkl. Auto-Scroll und Kategoriewechsel), Menü-Schließen und
  Verlassen des Vollbilds per Zurück, Farbtasten, Zeiger-Modus, Adressbearbeitung
  erst per OK ohne doppelte Eingaben sowie die Wiedergabe-Optimierung beim Umschalten auf
  2× (Verwurfsquote 27–47 % → 6–8 %, effektive Geschwindigkeit 1,1–1,9× → 2,00×).
  Andere Seiten, Geräte und Emulatoren wurden nicht im Einzelnen getestet.
