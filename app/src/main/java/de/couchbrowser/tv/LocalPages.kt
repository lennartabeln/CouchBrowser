package de.couchbrowser.tv

import android.net.Uri
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Lokale Seiten (Startseite, Blockiert-Hinweis, Fehlerseite), die per loadDataWithBaseURL
 * geladen werden. Buttons sind einfache Links auf tvhome://... und werden in MainActivity
 * abgefangen - so wird keine JavaScript-Bridge benoetigt.
 */
object LocalPages {

    fun esc(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun renderHome(bookmarks: List<Bookmark>, blockedRequests: Int, rules: Int, enabled: Boolean): String {
        val tiles = if (bookmarks.isEmpty()) {
            """<div class="empty">Noch keine Lesezeichen. Öffne eine Seite und tippe oben im Menü auf das Stern-Symbol, um sie hier abzulegen.</div>"""
        } else {
            bookmarks.joinToString("\n") { bookmark -> renderTile(bookmark) }
        }

        return """<!doctype html>
<html lang="de">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Couch Browser – Start</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  html, body { margin: 0; min-height: 100%; }
  body {
    background: #0b1017;
    background-image: radial-gradient(1100px 560px at 88% -12%, #1c3350 0%, rgba(11,16,23,0) 62%);
    color: #f5f7fa;
    font-family: Roboto, "Noto Sans", Arial, sans-serif;
    padding: 38px 44px 42px;
    -webkit-user-select: none;
    user-select: none;
  }
  header { max-width: 1300px; }
  h1 { margin: 0; font-size: 38px; font-weight: 700; letter-spacing: .3px; }
  h1 span { color: #ffb300; }
  .sub { margin: 6px 0 0; font-size: 18px; color: #93a6bb; }
  form { display: flex; gap: 14px; max-width: 1100px; margin: 26px 0 34px; }
  #q {
    flex: 1; min-width: 0; height: 62px; padding: 0 22px;
    font-size: 24px; color: #fff; background: #111a24;
    border: 3px solid #2a3a4f; border-radius: 14px; outline: none;
    -webkit-user-select: text; user-select: text;
  }
  #q::placeholder { color: #7d90a6; }
  #q:focus { border-color: #ffb300; box-shadow: 0 0 0 4px rgba(255,179,0,.22); }
  button {
    height: 62px; padding: 0 32px; border: 0; border-radius: 14px;
    background: #ffb300; color: #1a1200; font-size: 24px; font-weight: 700;
    font-family: inherit; cursor: pointer;
  }
  button:active { background: #ffc433; }
  .section {
    display: flex; align-items: baseline; gap: 14px;
    margin: 0 0 16px; font-size: 24px; font-weight: 700;
  }
  .section small { font-size: 16px; font-weight: 400; color: #8fa3b8; }
  .grid {
    display: grid; grid-template-columns: repeat(auto-fill, minmax(228px, 1fr));
    gap: 16px; max-width: 1500px;
  }
  .tile { position: relative; }
  .tile a.main {
    display: flex; align-items: center; gap: 12px;
    height: 96px; padding: 14px 38px 14px 14px;
    border-radius: 16px; text-decoration: none; color: #fff;
    background: linear-gradient(135deg, #1b2b3e 0%, #131c27 100%);
    border: 2px solid #263a52;
  }
  .tile a.main:active { border-color: #ffb300; background: #22364d; }
  .badge {
    flex: 0 0 auto; width: 46px; height: 46px; border-radius: 13px;
    display: flex; align-items: center; justify-content: center;
    font-size: 24px; font-weight: 700; color: #fff;
  }
  .meta { min-width: 0; display: flex; flex-direction: column; gap: 4px; }
  .name { font-size: 20px; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .host { font-size: 15px; color: #93a6bb; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  a.del {
    position: absolute; top: -9px; right: -9px;
    width: 34px; height: 34px; border-radius: 17px;
    background: #2a394c; color: #dbe5ef; border: 2px solid #0b1017;
    text-decoration: none; font-size: 21px; line-height: 30px; text-align: center;
    font-weight: 700;
  }
  a.del:active { background: #e5484d; color: #fff; }
  .empty {
    max-width: 860px; padding: 22px 24px; border-radius: 16px;
    border: 2px dashed #2d425a; color: #a9bacd; font-size: 19px; line-height: 1.5;
  }
  footer {
    max-width: 1280px; margin-top: 34px; padding-top: 18px;
    border-top: 1px solid #1c2a3a;
    color: #8fa3b8; font-size: 16px; line-height: 1.7;
  }
  footer b { color: #cfdae6; font-weight: 600; }
  .stats { margin-top: 8px; color: #6f8499; font-size: 14px; }
</style>
</head>
<body>
<header>
  <h1>Couch <span>Browser</span></h1>
  <p class="sub">Webbrowser für Android TV &amp; Google TV</p>
</header>

<form id="f" action="tvhome://search" method="get" onsubmit="return go();">
  <input id="q" name="q" type="text" autocomplete="off" autocapitalize="off" autocorrect="off"
         spellcheck="false" enterkeyhint="go" placeholder="Adresse oder Suchbegriff eingeben">
  <button type="submit">Öffnen</button>
</form>

<div class="section">Lesezeichen <small>${bookmarks.size} gespeichert</small></div>
<div class="grid">
$tiles
</div>

<footer>
  <b>Steuerkreuz</b> springt von Element zu Element &nbsp;·&nbsp; <b>OK</b> aktiviert oder tippt an &nbsp;·&nbsp; <b>Zurück</b> eine Seite zurück<br>
  <b>Menü- oder Such-Taste</b> öffnet Adressleiste, Lesezeichen, Schutz, A/V-Synchronität &amp; die Umschaltung zwischen Direkt- und Zeigersteuerung; fokussierte Schaltflächen zeigen oben einen Tooltip.<br>
  <b>Farbtasten:</b> Rot = Menü &nbsp;·&nbsp; Grün = Vollbild &nbsp;·&nbsp; Gelb = Neu laden (F5) &nbsp;·&nbsp; Blau = Direkt/Zeiger<br>
  Im Zeiger-Modus bewegt das Steuerkreuz den Zeiger; am oberen oder unteren Bildschirmrand wird gescrollt.<br>
  Im Seiten-Vollbild eines Players schaltet Blau den Zeiger ein/aus. Im Direkt-Modus springt das Steuerkreuz Tab-ähnlich durch die Player-Bedienung; in offenen Menüs scrollt Hoch/Runter, Links/Rechts wechselt die Kategorie, OK wählt und Zurück schließt das Menü.
  <div class="stats">Werbe- &amp; Popup-Schutz: ${if (enabled) "aktiv" else "aus"} · $rules Filterregeln · $blockedRequests Anfragen blockiert</div>
</footer>

<script>
  function go() {
    var input = document.getElementById('q');
    var value = input.value.trim();
    if (!value) { input.focus(); return false; }
    window.location.href = 'tvhome://search?q=' + encodeURIComponent(value);
    return false;
  }
</script>
</body>
</html>"""
    }

    private fun renderTile(bookmark: Bookmark): String {
        val title = esc(bookmark.title)
        val url = bookmark.url
        val host = esc(Uri.parse(url).host?.removePrefix("www.") ?: url)
        val encoded = enc(url)
        val hue = abs(title.lowercase().hashCode()) % 360
        val letter = esc(title.trim().take(1).uppercase().ifEmpty { "•" })
        return """  <div class="tile">
    <a class="main" href="tvhome://open?url=$encoded">
      <span class="badge" style="background:hsl($hue, 48%, 36%)">$letter</span>
      <span class="meta"><span class="name">$title</span><span class="host">$host</span></span>
    </a>
    <a class="del" href="tvhome://remove?u=$encoded" title="Lesezeichen entfernen">×</a>
  </div>"""
    }

    fun renderBlocked(host: String): String {
        val safeHost = esc(host)
        return """<!doctype html>
<html lang="de">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Blockiert</title>
<style>
  :root { color-scheme: dark; }
  html, body { margin: 0; height: 100%; }
  body {
    display: flex; align-items: center; justify-content: center;
    background: #0b1017; color: #f5f7fa;
    font-family: Roboto, "Noto Sans", Arial, sans-serif;
  }
  .card { max-width: 760px; padding: 36px 44px; text-align: center; }
  .mark {
    width: 84px; height: 84px; margin: 0 auto 22px; border-radius: 42px;
    border: 5px solid #ffb300; color: #ffb300; font-size: 46px; font-weight: 700;
    line-height: 74px;
  }
  h1 { margin: 0 0 14px; font-size: 38px; }
  p { margin: 0 0 14px; font-size: 22px; line-height: 1.55; color: #c3d0de; }
  p.hint { font-size: 18px; color: #8fa3b8; }
  b { color: #fff; }
  .row { display: flex; gap: 16px; justify-content: center; margin-top: 28px; }
  a.btn {
    display: inline-block; padding: 15px 32px; border-radius: 12px;
    background: #1f2a37; color: #fff; font-size: 22px; font-weight: 700; text-decoration: none;
    border: 2px solid #31445b;
  }
  a.btn.primary { background: #ffb300; color: #1a1200; border-color: #ffb300; }
  a.btn:active { border-color: #ffb300; background: #2a3a4f; }
  a.btn.primary:active { background: #ffc433; }
</style>
</head>
<body>
  <div class="card">
    <div class="mark">!</div>
    <h1>Domain blockiert</h1>
    <p><b>$safeHost</b> steht auf der Werbe- bzw. Tracking-Blockliste und wurde nicht geladen.</p>
    <p class="hint">Der Schutz lässt sich im Menü unter dem Schild-Symbol vorübergehend ausschalten.</p>
    <div class="row">
      <a class="btn primary" href="tvhome://back">Zurück</a>
      <a class="btn" href="tvhome://home">Startseite</a>
    </div>
  </div>
</body>
</html>"""
    }

    fun renderError(failedUrl: String, description: String): String {
        val safeUrl = esc(failedUrl)
        val safeDescription = esc(description)
        val retry = enc(failedUrl)
        return """<!doctype html>
<html lang="de">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Seite nicht erreichbar</title>
<style>
  :root { color-scheme: dark; }
  html, body { margin: 0; height: 100%; }
  body {
    display: flex; align-items: center; justify-content: center;
    background: #0b1017; color: #f5f7fa;
    font-family: Roboto, "Noto Sans", Arial, sans-serif;
  }
  .card { max-width: 780px; padding: 36px 44px; text-align: center; }
  .mark {
    width: 84px; height: 84px; margin: 0 auto 22px; border-radius: 42px;
    border: 5px solid #ffb300; color: #ffb300; font-size: 46px; font-weight: 700;
    line-height: 74px;
  }
  h1 { margin: 0 0 14px; font-size: 38px; }
  p { margin: 0 0 14px; font-size: 22px; line-height: 1.55; color: #c3d0de; }
  p.hint { font-size: 18px; color: #8fa3b8; }
  code { display: block; margin-top: 10px; padding: 10px 14px; border-radius: 10px; background: #111a24; color: #9fb0c3; font-size: 15px; word-break: break-all; }
  .row { display: flex; gap: 16px; justify-content: center; margin-top: 28px; }
  a.btn {
    display: inline-block; padding: 15px 32px; border-radius: 12px;
    background: #1f2a37; color: #fff; font-size: 22px; font-weight: 700; text-decoration: none;
    border: 2px solid #31445b;
  }
  a.btn.primary { background: #ffb300; color: #1a1200; border-color: #ffb300; }
  a.btn:active { border-color: #ffb300; background: #2a3a4f; }
  a.btn.primary:active { background: #ffc433; }
</style>
</head>
<body>
  <div class="card">
    <div class="mark">!</div>
    <h1>Seite nicht erreichbar</h1>
    <p>Die Verbindung zu dieser Adresse ist fehlgeschlagen. Prüfe die Internetverbindung oder die Schreibweise.</p>
    <code>$safeUrl</code>
    <p class="hint">$safeDescription</p>
    <div class="row">
      <a class="btn primary" href="tvhome://retry?url=$retry">Erneut versuchen</a>
      <a class="btn" href="tvhome://home">Startseite</a>
    </div>
  </div>
</body>
</html>"""
    }
}
