package de.couchbrowser.tv

import android.net.Uri
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Local pages (home page, blocked notice, error page) loaded via loadDataWithBaseURL.
 * Buttons are simple links to tvhome://... and are intercepted in MainActivity,
 * so no JavaScript bridge is required.
 */
object LocalPages {

    fun esc(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun renderHome(
        bookmarks: List<Bookmark>,
        blockedRequests: Int,
        rules: Int,
        enabled: Boolean,
        undoTitle: String? = null
    ): String {
        val tiles = if (bookmarks.isEmpty()) {
            """<div class="empty">No bookmarks yet. Open a page and press the star button in the top menu to save it here.</div>"""
        } else {
            bookmarks.joinToString("\n") { bookmark -> renderTile(bookmark) }
        }
        val undoBar = if (undoTitle.isNullOrBlank()) "" else {
            """<div class="undo-bar" id="undoBar"><span>Bookmark removed: <b>${esc(undoTitle)}</b></span><a class="undo-btn" href="tvhome://undo">Undo</a></div>"""
        }

        return """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Couch Browser – Home</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  html, body { margin: 0; min-height: 100%; }
  body {
    background: #0a0f1a;
    background-image: linear-gradient(160deg, #10192b 0%, #0a0f1a 58%, #070b14 100%);
    color: #f5f7fa;
    font-family: Roboto, "Noto Sans", Arial, sans-serif;
    padding: 32px 44px 42px;
    -webkit-user-select: none;
    user-select: none;
  }
  header.brand { max-width: 1300px; display: flex; align-items: center; gap: 16px; }
  .brand-mark {
    width: 62px; height: 62px; flex: 0 0 auto; border-radius: 19px;
    display: flex; align-items: center; justify-content: center;
    background: linear-gradient(145deg, #243456 0%, #0c1120 100%);
    border: 1px solid rgba(255,255,255,.14);
  }
  .brand-mark svg { width: 44px; height: 44px; display: block; }
  h1 { margin: 0; font-size: 42px; font-weight: 800; letter-spacing: -.7px; line-height: 1.08; }
  h1 span { color: #c855e6; }
  .sub { margin: 6px 0 0; font-size: 17px; color: #9fb2c9; }
  form {
    display: flex; gap: 10px; max-width: 1100px; margin: 24px 0 30px; padding: 8px;
    background: rgba(17,26,38,.78); border: 1px solid rgba(255,255,255,.10);
    border-radius: 20px;
  }
  #q {
    flex: 1; min-width: 0; height: 56px; padding: 0 20px;
    font-size: 22px; color: #fff; background: transparent;
    border: 2px solid transparent; border-radius: 14px; outline: none;
    -webkit-user-select: text; user-select: text;
  }
  #q::placeholder { color: #7d90a6; }
  #q:focus { background: #0b1118; border-color: #c855e6; box-shadow: 0 0 0 4px rgba(200,85,230,.16); }
  button {
    height: 56px; padding: 0 30px; border: 0; border-radius: 14px;
    background: #c855e6;
    color: #16091e; font-size: 21px; font-weight: 800;
    font-family: inherit; cursor: pointer;
  }
  button:active { background: #d787ea; }
  .section {
    display: flex; align-items: baseline; gap: 14px;
    margin: 0 0 16px; font-size: 24px; font-weight: 700;
  }
  .section small {
    font-size: 14px; font-weight: 500; color: #a9bdd4;
    padding: 3px 10px; border-radius: 999px;
    background: rgba(255,255,255,.06); border: 1px solid rgba(255,255,255,.08);
  }
  .grid {
    display: grid; grid-template-columns: repeat(auto-fill, minmax(228px, 1fr));
    gap: 30px 16px; max-width: 1500px;
  }
  .tile { position: relative; }
  .tile a.main {
    display: flex; align-items: center; gap: 12px;
    height: 96px; padding: 14px;
    border-radius: 18px; text-decoration: none; color: #fff;
    background: linear-gradient(135deg, rgba(31,47,72,.96) 0%, rgba(14,21,34,.97) 100%);
    border: 1px solid rgba(255,255,255,.10);
  }
  .tile a.main:active { border-color: #c855e6; background: #22364d; }
  .tile a.main:focus {
    outline: 3px solid #c855e6; outline-offset: 3px;
    background: linear-gradient(135deg, rgba(40,59,90,.98) 0%, rgba(19,28,45,.98) 100%);
    box-shadow: 0 0 0 6px rgba(0,0,0,.55), 0 0 20px rgba(200,85,230,.32);
  }
  .tile a.main:focus::after {
    content: "Hold OK for options";
    position: absolute; left: 50%; top: calc(100% + 4px); transform: translateX(-50%);
    padding: 4px 10px; border-radius: 8px; background: rgba(0,0,0,.9);
    border: 1px solid #c855e6; color: #fff; font-size: 13px; white-space: nowrap;
    pointer-events: none; z-index: 2;
  }
  .tile.moving a.main {
    border-color: #c855e6;
    background: #22364d;
    box-shadow: 0 0 0 4px rgba(200,85,230,.45), 0 0 22px rgba(200,85,230,.40);
  }
  .tile.moving a.main:focus::after {
    content: "D-pad: move · OK: save · Back: cancel";
  }
  #moveHint {
    position: fixed; left: 50%; bottom: 18px; transform: translateX(-50%);
    padding: 10px 18px; border-radius: 999px; background: #c855e6; color: #1a0a20;
    font-size: 16px; font-weight: 700; z-index: 50; box-shadow: 0 4px 16px rgba(0,0,0,.5);
    pointer-events: none;
  }
  .undo-bar {
    display: flex; align-items: center; gap: 14px;
    max-width: 900px; margin: 0 0 22px; padding: 12px 16px;
    border-radius: 14px; background: rgba(27,43,62,.85); border: 1px solid rgba(255,255,255,.10);
    font-size: 16px;
  }
  .undo-bar a {
    padding: 8px 16px; border-radius: 9px; background: #c855e6; color: #1a0a20;
    text-decoration: none; font-weight: 700;
  }
  .update-note {
    display: none; margin-left: 18px; padding: 4px 10px;
    border-radius: 999px; background: #163B2B; border: 1px solid #4CAF78;
    color: #B8E8CA; font-size: 14px; font-weight: 500; letter-spacing: 0;
    text-decoration: none; vertical-align: middle;
  }
  .update-note:focus { outline: 3px solid #c855e6; outline-offset: 2px; }
  .badge {
    flex: 0 0 auto; width: 46px; height: 46px; border-radius: 14px;
    display: flex; align-items: center; justify-content: center;
    font-size: 24px; font-weight: 700; color: #fff;
  }
  .meta { min-width: 0; display: flex; flex-direction: column; gap: 4px; }
  .name { font-size: 20px; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .host { font-size: 15px; color: #93a6bb; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .empty {
    max-width: 860px; padding: 22px 24px; border-radius: 18px;
    border: 2px dashed #2d425a; color: #a9bacd; font-size: 19px; line-height: 1.5;
  }
  footer {
    max-width: 1280px; margin-top: 34px; padding-top: 18px;
    border-top: 1px solid rgba(255,255,255,.08);
    color: #8fa3b8; font-size: 16px; line-height: 1.7;
  }
  footer b { color: #cfdae6; font-weight: 600; }
  .stats { margin-top: 8px; color: #6f8499; font-size: 14px; }
</style>
</head>
<body>
<header class="brand">
  <div class="brand-mark" aria-hidden="true">
    <svg viewBox="0 0 64 64" xmlns="http://www.w3.org/2000/svg">
      <g transform="translate(0 3.5)">
        <rect x="10" y="14" width="44" height="29" rx="8" fill="none" stroke="#F6F4FF" stroke-width="3.4"/>
        <path d="M28 21.5 L40 28.5 L28 35.5 Z" fill="#C855E6"/>
      </g>
    </svg>
  </div>
  <div>
    <h1>Couch <span>Browser</span><a class="update-note" id="updateNote" href="tvhome://update"></a></h1>
    <p class="sub">Web browser for Android TV &amp; Google TV</p>
  </div>
</header>

<form id="f" action="tvhome://search" method="get" onsubmit="return go();">
  <input id="q" name="q" type="text" autocomplete="off" autocapitalize="off" autocorrect="off"
         spellcheck="false" enterkeyhint="go" data-tv-first-focus="1"
         placeholder="Enter address or search term">
  <button type="submit">Open</button>
</form>

$undoBar
<div class="section">Bookmarks <small>${bookmarks.size} saved</small></div>
<div class="grid">
$tiles
</div>

<footer>
  <b>D-pad</b> moves between elements &nbsp;·&nbsp; <b>OK</b> activates or clicks &nbsp;·&nbsp; <b>Hold OK</b> on a bookmark tile for options &nbsp;·&nbsp; <b>Back</b> goes back one page<br>
  <b>Menu/Search/Settings</b> or <b>holding Back</b> opens the address bar, history, bookmarks, protection &amp; the switch between direct and pointer control (short Back still navigates back and closes the toolbar); focused buttons show a tooltip below the toolbar.<br>
  <b>Color buttons:</b> Red = menu &nbsp;·&nbsp; Green = player &nbsp;·&nbsp; Yellow = reload (F5) &nbsp;·&nbsp; Blue = direct/pointer<br>
  In pointer mode, the D-pad moves the pointer; scrolling happens at the top or bottom screen edge.<br>
  In the built-in player, the D-pad navigates the controls, Left/Right seeks (or moves the focused seekbar), when controls are hidden Down selects the seekbar and Up opens the controls, Up from the button row reaches the seekbar and Up at the top row or Down on the button row hides the controls again, and Back closes the player. The Green button or the toolbar player button opens the built-in player.
  <div class="stats">Ad &amp; popup blocker: ${if (enabled) "on" else "off"} · $rules filter rules · $blockedRequests requests blocked</div>
</footer>

<script>
  function go() {
    var input = document.getElementById('q');
    var value = input.value.trim();
    if (!value) { input.focus(); return false; }
    window.location.href = 'tvhome://search?q=' + encodeURIComponent(value);
    return false;
  }
  function tvTiles() {
    return Array.prototype.slice.call(document.querySelectorAll('.grid .tile'));
  }
  window.__tvHomeStartMove = function (url) {
    var tiles = tvTiles();
    for (var i = 0; i < tiles.length; i++) {
      tiles[i].classList.remove('moving');
      var a = tiles[i].querySelector('a.main');
      if (a && a.getAttribute('data-bookmark-url') === url) tiles[i].classList.add('moving');
    }
    var hint = document.getElementById('moveHint');
    if (!hint) {
      hint = document.createElement('div');
      hint.id = 'moveHint';
      hint.textContent = 'D-pad: move · OK: save · Back: cancel';
      document.body.appendChild(hint);
    }
  };
  window.__tvHomeStopMove = function () {
    var tiles = tvTiles();
    for (var i = 0; i < tiles.length; i++) tiles[i].classList.remove('moving');
    var hint = document.getElementById('moveHint');
    if (hint && hint.parentNode) hint.parentNode.removeChild(hint);
  };
  window.__tvHomeSetUpdate = function (label) {
    var note = document.getElementById('updateNote');
    if (!note) return;
    if (label) {
      note.textContent = label;
      note.style.display = 'inline-block';
    } else {
      note.textContent = '';
      note.style.display = 'none';
    }
  };
  window.__tvHomeMove = function (dx, dy) {
    var tiles = tvTiles();
    var cur = -1;
    for (var i = 0; i < tiles.length; i++) {
      if (tiles[i].classList.contains('moving')) { cur = i; break; }
    }
    if (cur < 0) return false;
    var target = -1;
    if (dx < 0) target = cur - 1;
    else if (dx > 0) target = cur + 1;
    else {
      var cr = tiles[cur].getBoundingClientRect();
      var ccx = (cr.left + cr.right) / 2, ccy = (cr.top + cr.bottom) / 2;
      var bestScore = Infinity;
      for (var j = 0; j < tiles.length; j++) {
        if (j === cur) continue;
        var r = tiles[j].getBoundingClientRect();
        var cx = (r.left + r.right) / 2, cy = (r.top + r.bottom) / 2;
        if (dy < 0 && cy >= ccy - 4) continue;
        if (dy > 0 && cy <= ccy + 4) continue;
        var score = Math.abs(cy - ccy) * 10 + Math.abs(cx - ccx);
        if (score < bestScore) { bestScore = score; target = j; }
      }
    }
    if (target < 0 || target >= tiles.length || target === cur) return false;
    var node = tiles[cur];
    var grid = node.parentNode;
    if (target > cur) grid.insertBefore(node, tiles[target].nextSibling);
    else grid.insertBefore(node, tiles[target]);
    return true;
  };
  window.__tvHomeGetOrder = function () {
    var tiles = tvTiles();
    var out = [];
    for (var i = 0; i < tiles.length; i++) {
      var a = tiles[i].querySelector('a.main');
      if (a) out.push(a.getAttribute('data-bookmark-url'));
    }
    return out;
  };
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
        val safeUrl = esc(url)
        return """  <div class="tile">
    <a class="main" href="tvhome://open?url=$encoded" data-bookmark-url="$safeUrl">
      <span class="badge" style="background:hsl($hue, 48%, 36%)">$letter</span>
      <span class="meta"><span class="name">$title</span><span class="host">$host</span></span>
    </a>
  </div>"""
    }

    fun renderBlocked(host: String): String {
        val safeHost = esc(host)
        return """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Blocked</title>
<style>
  :root { color-scheme: dark; }
  html, body { margin: 0; height: 100%; }
  body {
    display: flex; align-items: center; justify-content: center;
    background: #070b14;
    background-image:
      radial-gradient(900px 520px at 86% -10%, rgba(200,85,230,.30) 0%, rgba(7,11,20,0) 64%),
      radial-gradient(720px 460px at 6% 110%, rgba(77,215,254,.15) 0%, rgba(7,11,20,0) 62%),
      linear-gradient(160deg, #0b1222 0%, #070b14 60%, #0a0f1c 100%);
    color: #f5f7fa;
    font-family: Roboto, "Noto Sans", Arial, sans-serif;
  }
  .card {
    max-width: 760px; padding: 38px 44px; text-align: center;
    background: rgba(17,26,38,.78); border: 1px solid rgba(255,255,255,.10);
    border-radius: 28px; box-shadow: 0 24px 60px rgba(0,0,0,.35);
  }
  .mark {
    width: 84px; height: 84px; margin: 0 auto 22px; border-radius: 26px;
    background: linear-gradient(145deg, #2a3a5e, #141a2e);
    border: 1px solid rgba(200,85,230,.45); color: #d58bff;
    font-size: 44px; font-weight: 800; line-height: 82px;
    box-shadow: 0 0 28px rgba(200,85,230,.25);
  }
  h1 { margin: 0 0 14px; font-size: 38px; font-weight: 800; letter-spacing: -.4px; }
  p { margin: 0 0 14px; font-size: 22px; line-height: 1.55; color: #c3d0de; }
  p.hint { font-size: 18px; color: #8fa3b8; }
  b { color: #fff; }
  .row { display: flex; gap: 16px; justify-content: center; margin-top: 28px; }
  a.btn {
    display: inline-block; padding: 15px 32px; border-radius: 14px;
    background: rgba(255,255,255,.07); color: #fff; font-size: 22px; font-weight: 700;
    text-decoration: none; border: 1px solid rgba(255,255,255,.14);
  }
  a.btn.primary {
    background: linear-gradient(135deg, #e09bff 0%, #c855e6 58%, #a67cff 100%);
    color: #16091e; border: 0; box-shadow: 0 8px 22px rgba(200,85,230,.26);
  }
  a.btn:active { border-color: #c855e6; background: #2a3a4f; }
  a.btn.primary:active { filter: brightness(1.08); background: linear-gradient(135deg, #e09bff 0%, #c855e6 58%, #a67cff 100%); }
</style>
</head>
<body>
  <div class="card">
    <div class="mark">!</div>
    <h1>Domain blocked</h1>
    <p><b>$safeHost</b> is on the ad or tracking blocklist and was not loaded.</p>
    <p class="hint">You can temporarily disable protection in the menu under the shield icon.</p>
    <div class="row">
      <a class="btn primary" href="tvhome://back">Back</a>
      <a class="btn" href="tvhome://home">Home</a>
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
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Page not reachable</title>
<style>
  :root { color-scheme: dark; }
  html, body { margin: 0; height: 100%; }
  body {
    display: flex; align-items: center; justify-content: center;
    background: #070b14;
    background-image:
      radial-gradient(900px 520px at 86% -10%, rgba(200,85,230,.30) 0%, rgba(7,11,20,0) 64%),
      radial-gradient(720px 460px at 6% 110%, rgba(77,215,254,.15) 0%, rgba(7,11,20,0) 62%),
      linear-gradient(160deg, #0b1222 0%, #070b14 60%, #0a0f1c 100%);
    color: #f5f7fa;
    font-family: Roboto, "Noto Sans", Arial, sans-serif;
  }
  .card {
    max-width: 760px; padding: 38px 44px; text-align: center;
    background: rgba(17,26,38,.78); border: 1px solid rgba(255,255,255,.10);
    border-radius: 28px; box-shadow: 0 24px 60px rgba(0,0,0,.35);
  }
  .mark {
    width: 84px; height: 84px; margin: 0 auto 22px; border-radius: 26px;
    background: linear-gradient(145deg, #2a3a5e, #141a2e);
    border: 1px solid rgba(200,85,230,.45); color: #d58bff;
    font-size: 44px; font-weight: 800; line-height: 82px;
    box-shadow: 0 0 28px rgba(200,85,230,.25);
  }
  h1 { margin: 0 0 14px; font-size: 38px; font-weight: 800; letter-spacing: -.4px; }
  p { margin: 0 0 14px; font-size: 22px; line-height: 1.55; color: #c3d0de; }
  p.hint { font-size: 18px; color: #8fa3b8; }
  b { color: #fff; }
  code { display: block; margin-top: 10px; padding: 10px 14px; border-radius: 10px; background: #111a24; color: #9fb0c3; font-size: 15px; word-break: break-all; }
  .row { display: flex; gap: 16px; justify-content: center; margin-top: 28px; }
  a.btn {
    display: inline-block; padding: 15px 32px; border-radius: 14px;
    background: rgba(255,255,255,.07); color: #fff; font-size: 22px; font-weight: 700;
    text-decoration: none; border: 1px solid rgba(255,255,255,.14);
  }
  a.btn.primary {
    background: linear-gradient(135deg, #e09bff 0%, #c855e6 58%, #a67cff 100%);
    color: #16091e; border: 0; box-shadow: 0 8px 22px rgba(200,85,230,.26);
  }
  a.btn:active { border-color: #c855e6; background: #2a3a4f; }
  a.btn.primary:active { filter: brightness(1.08); background: linear-gradient(135deg, #e09bff 0%, #c855e6 58%, #a67cff 100%); }
</style>
</head>
<body>
  <div class="card">
    <div class="mark">!</div>
    <h1>Page not reachable</h1>
    <p>The connection to this address failed. Check your internet connection or the spelling.</p>
    <code>$safeUrl</code>
    <p class="hint">$safeDescription</p>
    <div class="row">
      <a class="btn primary" href="tvhome://retry?url=$retry">Try again</a>
      <a class="btn" href="tvhome://home">Home</a>
    </div>
  </div>
</body>
</html>"""
    }
}
