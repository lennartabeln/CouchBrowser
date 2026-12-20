package de.couchbrowser.tv

/**
 * JavaScript fuer die direkte D-Pad-Steuerung ("Direkt-Modus").
 *
 * Wird per Document-Start-Script und zusaetzlich per evaluateJavascript injiziert.
 * Stellt window.__tvNav mit move(dx,dy), activate(), scrollPage(dir), setMode(mode, autoFocus) bereit.
 * Bewusst ES5-kompatibel gehalten, damit auch aeltere WebView-Versionen damit laufen.
 */
internal object NavScript {

    const val JS = """
(function () {
  if (window.__tvNav) return;

  var BASE = 'a[href],button,iframe,input:not([type="hidden"]),select,textarea,summary,video[controls],audio[controls],[tabindex],[role="button"],[role="link"],[role="tab"],[role="menuitem"],[role="option"],[role="checkbox"],[role="radio"],[role="switch"],[onclick],[contenteditable]:not([contenteditable="false"])';

  var MODE = 'pointer';
  var current = null;
  var lastRect = null;
  var lastScrollX = 0;
  var lastScrollY = 0;
  var watchMisses = 0;
  var menuHost = null;
  var styleEl = null;
  var extras = [];
  var extrasDirty = true;
  var lastScan = 0;

  // Seiten-Vollbild: markiertes iframe/Video fuellt den gesamten Bildschirm.
  var fsEl = null;
  var fsPrevStyle = null;
  var fsTabSaved = null;

  // Blendet alle fokussierbaren Elemente ausserhalb des Vollbild-Elements aus der
  // Tab-Reihenfolge aus, damit die native Tab-Steuerung nur im Player-Frame landet
  // und nicht durch unsichtbare Elemente der Hauptseite darunter wandert.
  function disableBackgroundTabbables(el) {
    restoreBackgroundTabbables();
    var saved = [];
    var sel = 'a[href],area[href],button,input,select,textarea,iframe,frame,object,embed,summary,[tabindex],[contenteditable=""],[contenteditable="true"]';
    var all;
    try { all = document.querySelectorAll(sel); } catch (e) { return; }
    for (var i = 0; i < all.length; i++) {
      var node = all[i];
      if (!node || node === el) continue;
      try { if (el && el.contains && el.contains(node)) continue; } catch (e) { continue; }
      if (node.getAttribute('data-tv-fs-tab')) continue;
      saved.push({ el: node, had: node.hasAttribute('tabindex'), val: node.getAttribute('tabindex') });
      try {
        node.setAttribute('data-tv-fs-tab', '1');
        node.setAttribute('tabindex', '-1');
      } catch (e2) { saved.pop(); }
    }
    fsTabSaved = saved;
  }

  function restoreBackgroundTabbables() {
    if (!fsTabSaved) return;
    var saved = fsTabSaved;
    fsTabSaved = null;
    for (var i = 0; i < saved.length; i++) {
      try {
        var node = saved[i].el;
        node.removeAttribute('data-tv-fs-tab');
        if (saved[i].had) node.setAttribute('tabindex', saved[i].val);
        else node.removeAttribute('tabindex');
      } catch (e) {}
    }
  }

  // Meldet den Vollbild-Zustand an die App (wird von MainActivity.onConsoleMessage gelesen),
  // damit Zeiger-/Tastensteuerung und Seiten-Vollbild immer synchron sind.
  function notifyFs(on) {
    try { console.log('__tvNavFs:' + (on ? '1' : '0')); } catch (e) {}
  }

  function now() { return Date.now(); }

  function isConn(el) {
    if (!el) return false;
    if ('isConnected' in el) return !!el.isConnected;
    return !!(document.documentElement && document.documentElement.contains(el));
  }

  function rectOf(el) {
    try { return el.getBoundingClientRect(); } catch (e) { return null; }
  }

  function isEditable(el) {
    if (!el || el.nodeType !== 1) return false;
    var tag = el.tagName;
    if (tag === 'TEXTAREA' || tag === 'SELECT') return true;
    if (tag === 'INPUT') {
      var t = (el.getAttribute('type') || 'text').toLowerCase();
      return t !== 'button' && t !== 'submit' && t !== 'reset' && t !== 'checkbox' &&
        t !== 'radio' && t !== 'range' && t !== 'color' && t !== 'file' && t !== 'image';
    }
    return !!el.isContentEditable;
  }

  // ---------------------------------------------------------------------------------------
  // Styles und Menue-Knopf
  // ---------------------------------------------------------------------------------------

  function installStyle() {
    if (styleEl && isConn(styleEl)) return;
    styleEl = document.createElement('style');
    styleEl.id = '__tv_nav_style';
    styleEl.textContent = '.__tv_focus_ring{outline:4px solid #ffb300 !important;outline-offset:3px !important;box-shadow:0 0 0 6px rgba(0,0,0,.6),0 0 18px rgba(255,179,0,.55) !important;}' +
      'html.__tv_fs_active,html.__tv_fs_active body{overflow:hidden !important;}' +
      'html.__tv_fs_active .__tv_focus_ring{outline:none !important;box-shadow:none !important;}';
    try { (document.head || document.documentElement).appendChild(styleEl); } catch (e) {}
  }

  // Kein schwebendes Burger-Menue mehr auf Webseiten: die Werkzeugleiste wird ueber die
  // Menue-Taste oder die rote Farbtaste geoeffnet.
  function ensureMenu() {
    return null;
  }

  // ---------------------------------------------------------------------------------------
  // Kandidaten sammeln
  // ---------------------------------------------------------------------------------------

  function baseElements() {
    var out = [];
    try {
      var nodes = document.querySelectorAll(BASE);
      for (var i = 0; i < nodes.length; i++) out.push(nodes[i]);
    } catch (e) {}
    return out;
  }

  function pointerExtras() {
    if (!document.body) return [];
    var t = now();
    if (lastScan > 0 && t - lastScan < 900) return extras;
    if (!extrasDirty && lastScan > 0 && t - lastScan < 2400) return extras;
    extrasDirty = false;
    lastScan = t;
    var found = [];
    var all;
    try { all = document.body.querySelectorAll('*'); } catch (e) { all = []; }
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      if (!el || el === menuHost) continue;
      var id = el.id || '';
      if (id === '__tv_nav_style' || id === '__tv_menu_host') continue;
      var tag = el.tagName;
      if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'LINK' || tag === 'META' || tag === 'BR' || tag === 'OPTION') continue;
      try { if (el.closest && el.closest(BASE)) continue; } catch (e) {}
      var cs;
      try { cs = getComputedStyle(el); } catch (e) { continue; }
      if (!cs || cs.cursor !== 'pointer') continue;
      var p = el.parentElement;
      if (p && p !== document.body) {
        try { if (getComputedStyle(p).cursor === 'pointer') continue; } catch (e) {}
      }
      found.push(el);
    }
    extras = found;
    return extras;
  }

  function collect() {
    var arr = [];
    var seen = [];
    function add(el) {
      if (!el) return;
      for (var i = 0; i < seen.length; i++) if (seen[i] === el) return;
      seen.push(el);
      arr.push(el);
    }
    var b = baseElements();
    for (var i = 0; i < b.length; i++) add(b[i]);
    var ex = pointerExtras();
    for (var j = 0; j < ex.length; j++) add(ex[j]);
    if (MODE === 'direct' && menuHost && isConn(menuHost)) add(menuHost);
    return arr;
  }

  function isCandidateVisible(el) {
    if (!isConn(el)) return false;
    if (el.disabled) return false;
    // Vom Schutz ausgeblendete Overlays und Werbe-/Bait-Elemente nicht anvisieren.
    try {
      if (window.__couchShield) {
        if (window.__couchShield.isHidden && window.__couchShield.isHidden(el)) return false;
        if (window.__couchShield.isBait && window.__couchShield.isBait(el)) return false;
      }
    } catch (e) {}
    var r = rectOf(el);
    if (!r || r.width < 4 || r.height < 4) return false;
    var vw = window.innerWidth || 0;
    var vh = window.innerHeight || 0;
    if (vw <= 0 || vh <= 0) return false;
    var overlapW = Math.min(r.right, vw) - Math.max(r.left, 0);
    var overlapH = Math.min(r.bottom, vh) - Math.max(r.top, 0);
    if (overlapW < 4 || overlapH < 4) return false;
    var cs;
    try { cs = getComputedStyle(el); } catch (e) { return true; }
    if (!cs) return true;
    if (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse') return false;
    var op = parseFloat(cs.opacity);
    if (!isNaN(op) && op < 0.05) return false;
    if (el.getAttribute && el.getAttribute('aria-hidden') === 'true') return false;
    return true;
  }

  function candidates() {
    var els = collect();
    var out = [];
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (isCandidateVisible(el)) out.push({ el: el, r: rectOf(el) });
    }
    return out;
  }

  // ---------------------------------------------------------------------------------------
  // Auswahl und Fokus-Ring
  // ---------------------------------------------------------------------------------------

  function setRing(el) {
    if (!el) return;
    try { el.classList.add('__tv_focus_ring'); } catch (e) {}
  }

  function clearRing(el) {
    if (!el) return;
    try { el.classList.remove('__tv_focus_ring'); } catch (e) {}
  }

  function ensureVisible(el) {
    var r = rectOf(el);
    if (!r) return;
    var vw = window.innerWidth || 0;
    var vh = window.innerHeight || 0;
    var topLimit = 54;
    var bottomLimit = vh - 20;
    var leftLimit = 8;
    var rightLimit = vw - 8;
    if (r.top < topLimit || r.bottom > bottomLimit || r.left < leftLimit || r.right > rightLimit) {
      try {
        el.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' });
      } catch (e) {
        try { el.scrollIntoView(false); } catch (e2) {}
      }
    }
  }

  function select(el, shouldFocus) {
    if (!el) return;
    if (current && current !== el) clearRing(current);
    try {
      var ae = document.activeElement;
      if (ae && ae !== el && isEditable(ae) && ae.blur) ae.blur();
    } catch (e) {}
    current = el;
    setRing(el);
    if (shouldFocus !== false && el !== menuHost && !isEditable(el)) {
      try { el.focus({ preventScroll: true }); } catch (e) { try { el.focus(); } catch (e2) {} }
    }
    ensureVisible(el);
    // Erst nach dem Scrollen merken, damit die Koordinaten zur aktuellen Viewport-Position passen.
    var selectedRect = rectOf(el);
    if (selectedRect) {
      lastRect = {
        left: selectedRect.left, top: selectedRect.top,
        right: selectedRect.right, bottom: selectedRect.bottom,
        width: selectedRect.width, height: selectedRect.height
      };
      lastScrollX = window.scrollX || window.pageXOffset || 0;
      lastScrollY = window.scrollY || window.pageYOffset || 0;
    }
    updateFrameBox();
  }

  // iframes zeichnen den Outline-Ring in WebView nicht sichtbar ueber ihrem Inhalt.
  // Deshalb liegt fuer den Fall eines markierten iframes ein eigener Rahmen darueber.
  var frameBox = null;

  function ensureFrameBox() {
    if (frameBox && isConn(frameBox)) return frameBox;
    try {
      frameBox = document.createElement('div');
      frameBox.id = '__tv_frame_box';
      frameBox.style.cssText = 'position:fixed !important;display:none;box-sizing:border-box !important;margin:0 !important;padding:0 !important;border:4px solid #ffb300 !important;border-radius:6px !important;box-shadow:0 0 0 2px rgba(0,0,0,.65),0 0 18px rgba(255,179,0,.55) !important;pointer-events:none !important;z-index:2147483646 !important;background:transparent !important;';
      (document.documentElement || document.body).appendChild(frameBox);
    } catch (e) { frameBox = null; }
    return frameBox;
  }

  function updateFrameBox() {
    var show = false;
    if (!fsEl && MODE === 'direct' && current && isConn(current) && current.tagName === 'IFRAME') {
      try { show = isCandidateVisible(current); } catch (e) { show = false; }
    }
    var box = (frameBox && isConn(frameBox)) ? frameBox : (show ? ensureFrameBox() : null);
    if (!box) return;
    if (!show) {
      if (box.style.display !== 'none') box.style.display = 'none';
      return;
    }
    var r = rectOf(current);
    if (!r) { box.style.display = 'none'; return; }
    box.style.display = 'block';
    box.style.left = r.left + 'px';
    box.style.top = r.top + 'px';
    box.style.width = r.width + 'px';
    box.style.height = r.height + 'px';
  }

  // ---------------------------------------------------------------------------------------
  // Seiten-Vollbild fuer iframes und Videos
  // ---------------------------------------------------------------------------------------

  function enterFullscreen(el) {
    if (!el || !isConn(el)) return false;
    if (fsEl) {
      if (fsEl === el) return true;
      exitFullscreen();
    }
    fsPrevStyle = el.getAttribute('style');
    var props = {
      'position': 'fixed', 'left': '0', 'top': '0', 'right': 'auto', 'bottom': 'auto',
      'width': '100vw', 'height': '100vh', 'max-width': 'none', 'max-height': 'none',
      'min-width': '0', 'min-height': '0', 'margin': '0', 'padding': '0', 'border': '0',
      'border-radius': '0', 'z-index': '2147483644', 'background': '#000',
      'box-sizing': 'border-box', 'transform': 'none', 'object-fit': 'contain'
    };
    try {
      for (var k in props) {
        if (Object.prototype.hasOwnProperty.call(props, k)) {
          el.style.setProperty(k, props[k], 'important');
        }
      }
      el.setAttribute('data-tv-fullscreen', '1');
      fsEl = el;
      document.documentElement.classList.add('__tv_fs_active');
    } catch (e) {
      try { exitFullscreen(); } catch (e2) {}
      return false;
    }
    // Fokus eindeutig auf das Vollbild-Element legen, damit OK nie ein Element der
    // darunterliegenden Hauptseite aktiviert.
    if (current && current !== el) clearRing(current);
    current = el;
    setRing(el);
    try { disableBackgroundTabbables(el); } catch (e) {}
    try {
      if (el.focus) el.focus({ preventScroll: true });
    } catch (e) {
      try { if (el.focus) el.focus(); } catch (e2) {}
    }
    var vwF = window.innerWidth || 1;
    var vhF = window.innerHeight || 1;
    lastRect = { left: 0, top: 0, right: vwF, bottom: vhF, width: vwF, height: vhF };
    lastScrollX = window.scrollX || window.pageXOffset || 0;
    lastScrollY = window.scrollY || window.pageYOffset || 0;
    notifyFs(true);
    updateFrameBox();
    return true;
  }

  function exitFullscreen() {
    if (!fsEl) return false;
    var el = fsEl;
    fsEl = null;
    var stillThere = isConn(el);
    try {
      if (stillThere) {
        if (fsPrevStyle === null) el.removeAttribute('style');
        else el.setAttribute('style', fsPrevStyle);
        el.removeAttribute('data-tv-fullscreen');
      }
    } catch (e) {}
    fsPrevStyle = null;
    try { restoreBackgroundTabbables(); } catch (e) {}
    try { document.documentElement.classList.remove('__tv_fs_active'); } catch (e) {}
    if (current === el) {
      clearRing(el);
      current = null;
    }
    notifyFs(false);
    if (stillThere) {
      select(el, false);
    } else {
      updateFrameBox();
    }
    return true;
  }

  function findFsTarget() {
    if (current && isConn(current) &&
        (current.tagName === 'IFRAME' || current.tagName === 'VIDEO')) return current;
    var videos = document.querySelectorAll('video');
    for (var i = 0; i < videos.length; i++) {
      try {
        if (videos[i] && !videos[i].paused && isCandidateVisible(videos[i])) return videos[i];
      } catch (e) {}
    }
    var frames = document.querySelectorAll('iframe');
    var best = null;
    var bestArea = 0;
    var vw = window.innerWidth || 1;
    var vh = window.innerHeight || 1;
    for (var j = 0; j < frames.length; j++) {
      var f = frames[j];
      if (!isCandidateVisible(f)) continue;
      var r = rectOf(f);
      if (!r) continue;
      var area = Math.max(0, Math.min(r.right, vw) - Math.max(r.left, 0)) *
                 Math.max(0, Math.min(r.bottom, vh) - Math.max(r.top, 0));
      if (area >= vw * vh * 0.15 && area > bestArea) { bestArea = area; best = f; }
    }
    if (best) return best;
    for (var k = 0; k < videos.length; k++) {
      try { if (videos[k] && isCandidateVisible(videos[k])) return videos[k]; } catch (e) {}
    }
    return null;
  }

  function toggleFullscreen() {
    if (fsEl) { exitFullscreen(); return 'off'; }
    var target = findFsTarget();
    if (!target) return 'none';
    return enterFullscreen(target) ? 'on' : 'none';
  }

  // iframes generisch mit Fullscreen-/Autoplay-Rechten ausstatten, damit auch die
  // Fullscreen-Schaltflaeche eines eingebetteten Players funktioniert.
  function patchFrameAttrs() {
    try {
      var frames = document.querySelectorAll('iframe');
      for (var i = 0; i < frames.length; i++) {
        var f = frames[i];
        if (!f.hasAttribute('allowfullscreen')) f.setAttribute('allowfullscreen', '');
        var allow = f.getAttribute('allow') || '';
        if (allow.indexOf('fullscreen') < 0 && allow.indexOf('*') < 0) {
          f.setAttribute('allow', (allow ? allow + '; ' : '') +
            'fullscreen; autoplay; encrypted-media; picture-in-picture');
        }
      }
    } catch (e) {}
  }

  function clearFocus() {
    if (current) clearRing(current);
    current = null;
    updateFrameBox();
    try {
      var ae = document.activeElement;
      // Im Seiten-Vollbild bleibt das fokussierte iframe aktiv, damit die Bruecke
      // ihre Befehle nach einem Zeiger-/Direkt-Wechsel weiterhin dorthin leitet.
      if (fsEl && ae === fsEl) return;
      if (ae && ae !== document.body && ae !== document.documentElement && ae.blur) ae.blur();
    } catch (e) {}
  }

  function readingOrder(list) {
    var copy = list.slice();
    copy.sort(function (a, b) {
      var ra = Math.round(a.r.top / 20);
      var rb = Math.round(b.r.top / 20);
      if (ra !== rb) return ra - rb;
      if (Math.abs(a.r.left - b.r.left) > 1) return a.r.left - b.r.left;
      return a.r.top - b.r.top;
    });
    return copy;
  }

  function selectFirst() {
    if (fsEl && isConn(fsEl)) { select(fsEl, false); return true; }
    var list = candidates();
    var pool = [];
    for (var i = 0; i < list.length; i++) {
      if (list[i].el !== menuHost) pool.push(list[i]);
    }
    if (!pool.length) pool = list;
    if (!pool.length) return false;
    var sorted = readingOrder(pool);
    select(sorted[0].el, false);
    return true;
  }

  function selectNearestCenter() {
    var list = candidates();
    if (!list.length) return false;
    var pool = [];
    for (var i = 0; i < list.length; i++) {
      if (list[i].el !== menuHost) pool.push(list[i]);
    }
    if (!pool.length) pool = list;
    var vw = window.innerWidth || 1;
    var vh = window.innerHeight || 1;
    var best = null;
    var bestScore = Infinity;
    for (var j = 0; j < pool.length; j++) {
      var r = pool[j].r;
      var x = ((r.left + r.right) / 2 - vw / 2) / vw;
      var y = ((r.top + r.bottom) / 2 - vh / 2) / vh;
      var score = x * x + y * y;
      if (score < bestScore) { bestScore = score; best = pool[j]; }
    }
    if (best) { select(best.el, false); return true; }
    return false;
  }

  // ---------------------------------------------------------------------------------------
  // Fokus-Rettung, wenn das markierte Element verschwindet/ausgeblendet wird
  // (z. B. Play-Button der Seite wird nach dem Klick durch den Player-iframe ersetzt).
  // ---------------------------------------------------------------------------------------

  /** Letzte bekannte Position des markierten Elements, umgerechnet auf die aktuelle Scroll-Lage. */
  function anchorRect() {
    if (!lastRect) return null;
    var sx = window.scrollX || window.pageXOffset || 0;
    var sy = window.scrollY || window.pageYOffset || 0;
    var dx = sx - lastScrollX;
    var dy = sy - lastScrollY;
    return {
      left: lastRect.left - dx, right: lastRect.right - dx,
      top: lastRect.top - dy, bottom: lastRect.bottom - dy,
      width: lastRect.width, height: lastRect.height
    };
  }

  function intersectArea(a, b) {
    var w = Math.min(a.right, b.right) - Math.max(a.left, b.left);
    var h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
    return (w > 0 && h > 0) ? w * h : 0;
  }

  /**
   * Waehlt den besten Ersatzkandidaten fuer ein verschwundenes Element: bevorzugt, was die
   * alte Position ueberdeckt (z. B. iframe an Stelle des Play-Buttons), sonst das naechste Element.
   */
  function pickReplacement(list) {
    var anchor = anchorRect();
    var pool = [];
    for (var i = 0; i < list.length; i++) {
      if (list[i].el === current || list[i].el === menuHost) continue;
      pool.push(list[i]);
    }
    if (!pool.length) return null;
    if (!anchor) return null;
    var acx = (anchor.left + anchor.right) / 2;
    var acy = (anchor.top + anchor.bottom) / 2;
    var aarea = Math.max(1, anchor.width * anchor.height);
    var diag = Math.sqrt(Math.pow(window.innerWidth || 1, 2) + Math.pow(window.innerHeight || 1, 2)) || 1;
    var best = null;
    var bestScore = Infinity;
    for (var j = 0; j < pool.length; j++) {
      var r = pool[j].r;
      var cover = Math.min(1, intersectArea(anchor, r) / aarea);
      var cx = (r.left + r.right) / 2;
      var cy = (r.top + r.bottom) / 2;
      var dist = Math.sqrt(Math.pow(cx - acx, 2) + Math.pow(cy - acy, 2)) / diag;
      var score = dist - cover * 1.6;
      if (score < bestScore) { bestScore = score; best = pool[j]; }
    }
    return best;
  }

  /** Wird periodisch aufgerufen: reagiert, wenn das markierte Element unsichtbar/entfernt wurde. */
  function watchFocus() {
    if (fsEl) {
      // Vollbild-Element wurde von der Seite entfernt/ersetzt: Vollbild sauber beenden.
      if (!isConn(fsEl)) exitFullscreen();
      watchMisses = 0;
      return;
    }
    updateFrameBox();
    if (MODE !== 'direct') { watchMisses = 0; return; }
    if (!current) { watchMisses = 0; return; }
    if (isCandidateVisible(current)) { watchMisses = 0; return; }
    watchMisses++;
    // Ein paar Durchlaeufe warten, damit kurze Animationen/Umbrueche keinen Fokus-Sprung ausloesen.
    if (watchMisses < 3) return;
    watchMisses = 0;
    var old = current;
    var rep = pickReplacement(candidates());
    try { clearRing(old); } catch (e) {}
    current = null;
    if (rep) select(rep.el);
  }

  // ---------------------------------------------------------------------------------------
  // Raeumliche Navigation
  // ---------------------------------------------------------------------------------------

  function overlapLen(a1, a2, b1, b2) {
    return Math.max(0, Math.min(a2, b2) - Math.max(a1, b1));
  }

  function pickInDirection(curRect, list, dir) {
    var cx = (curRect.left + curRect.right) / 2;
    var cy = (curRect.top + curRect.bottom) / 2;
    var best = null;
    var bestScore = Infinity;
    for (var i = 0; i < list.length; i++) {
      var c = list[i];
      var r = c.r;
      var x = (r.left + r.right) / 2;
      var y = (r.top + r.bottom) / 2;
      var primary, secondary;
      if (dir === 'right') {
        if (x <= cx + 3) continue;
        primary = Math.max(0, x - cx);
        secondary = overlapLen(curRect.top, curRect.bottom, r.top, r.bottom) > 0 ? 0 : Math.abs(y - cy);
      } else if (dir === 'left') {
        if (x >= cx - 3) continue;
        primary = Math.max(0, cx - x);
        secondary = overlapLen(curRect.top, curRect.bottom, r.top, r.bottom) > 0 ? 0 : Math.abs(y - cy);
      } else if (dir === 'down') {
        if (y <= cy + 3) continue;
        primary = Math.max(0, y - cy);
        secondary = overlapLen(curRect.left, curRect.right, r.left, r.right) > 0 ? 0 : Math.abs(x - cx);
      } else {
        if (y >= cy - 3) continue;
        primary = Math.max(0, cy - y);
        secondary = overlapLen(curRect.left, curRect.right, r.left, r.right) > 0 ? 0 : Math.abs(x - cx);
      }
      var score = primary + secondary * 2.4;
      if (score < bestScore) { bestScore = score; best = c; }
    }
    return best;
  }

  // ---------------------------------------------------------------------------------------
  // Scrollen
  // ---------------------------------------------------------------------------------------

  function scrollableAncestor(el) {
    var p = el ? el.parentElement : null;
    while (p && p !== document.body && p !== document.documentElement) {
      try {
        var cs = getComputedStyle(p);
        if (cs && /(auto|scroll|overlay)/.test(cs.overflowY) && p.scrollHeight > p.clientHeight + 4) return p;
      } catch (e) {}
      p = p.parentElement;
    }
    return null;
  }

  function doWindowScroll(delta) {
    var se = document.scrollingElement || document.documentElement;
    var before = window.scrollY || window.pageYOffset || (se ? se.scrollTop : 0) || 0;
    try { window.scrollBy({ top: delta, left: 0, behavior: 'instant' }); }
    catch (e) { try { window.scrollBy(0, delta); } catch (e2) {} }
    var after = window.scrollY || window.pageYOffset || (se ? se.scrollTop : 0) || 0;
    if (Math.abs(after - before) <= 2 && se) {
      se.scrollTop = se.scrollTop + delta;
      after = window.scrollY || window.pageYOffset || se.scrollTop || 0;
    }
    return Math.abs(after - before) > 2;
  }

  function scrollPage(dir, reselect) {
    if (MODE !== 'direct') return false;
    var h = window.innerHeight || 600;
    var delta = dir * Math.round(h * 0.62);
    var scrolled = false;
    var anc = scrollableAncestor(current);
    if (anc) {
      var before = anc.scrollTop;
      try { anc.scrollBy({ top: delta, behavior: 'instant' }); }
      catch (e) { try { anc.scrollTop = before + delta; } catch (e2) {} }
      scrolled = Math.abs(anc.scrollTop - before) > 2;
    }
    if (!scrolled) scrolled = doWindowScroll(delta);
    if (!scrolled) return false;
    if (selectNearestCenter()) return true;
    clearFocus();
    return true;
  }

  // ---------------------------------------------------------------------------------------
  // Oeffentliche API
  // ---------------------------------------------------------------------------------------

  function move(dx, dy) {
    if (MODE !== 'direct') return false;
    if (fsEl) return true;
    installStyle();
    ensureMenu();
    var dir = dx > 0 ? 'right' : (dx < 0 ? 'left' : (dy > 0 ? 'down' : (dy < 0 ? 'up' : '')));
    if (!dir) return false;
    var list = candidates();
    var curRect = null;
    if (current && isConn(current)) {
      for (var i = 0; i < list.length; i++) {
        if (list[i].el === current) { curRect = list[i].r; break; }
      }
      if (!curRect) { clearRing(current); current = null; }
    }
    if (!curRect) {
      // Fokus-Element wurde entfernt/ersetzt (z. B. Play-Button -> iframe): von der letzten
      // Position aus in die gedrueckte Richtung weitergehen statt oben links neu zu starten.
      var anchor = anchorRect();
      var afterRemoval = anchor ? pickInDirection(anchor, list, dir) : null;
      if (afterRemoval) {
        select(afterRemoval.el);
        return true;
      }
      if (!anchor) {
        var rep = pickReplacement(list);
        if (rep) { select(rep.el); return true; }
      }
      if (!selectFirst()) {
        if (dir === 'down' || dir === 'up') scrollPage(dir === 'down' ? 1 : -1, false);
      }
      return true;
    }
    var others = [];
    for (var j = 0; j < list.length; j++) {
      if (list[j].el !== current) others.push(list[j]);
    }
    var best = pickInDirection(curRect, others, dir);
    if (best) { select(best.el); return true; }
    if (dir === 'down' || dir === 'up') scrollPage(dir === 'down' ? 1 : -1, true);
    return true;
  }

  function activate() {
    if (MODE !== 'direct') return '';
    installStyle();
    ensureMenu();
    // Im Seiten-Vollbild ist immer das Vollbild-Element das Ziel (nie ein Element der
    // Hauptseite darunter): Mitte antippen.
    if (fsEl && isConn(fsEl)) {
      if (current !== fsEl) {
        if (current) clearRing(current);
        current = fsEl;
        setRing(fsEl);
      }
      return 'fs:tap:0.50000:0.50000';
    }
    var list = candidates();
    var found = false;
    if (current) {
      for (var i = 0; i < list.length; i++) {
        if (list[i].el === current) { found = true; break; }
      }
    }
    if (!found) {
      // Element ist verschwunden/ausgeblendet (z. B. Play-Button -> geladener Player-iframe):
      // Ersatz an der letzten Position uebernehmen und direkt antippen.
      var rep = pickReplacement(list);
      if (rep) {
        if (current) { try { clearRing(current); } catch (e) {} }
        current = null;
        select(rep.el, false);
      } else {
        selectFirst();
        return '';
      }
    }
    var el = current;
    if (el === menuHost) return 'menu';
    // Grosse iframes/Videos (z. B. Player) beim Aktivieren direkt bildschirmfuellend zeigen.
    var enteredFs = false;
    if (!fsEl && el && (el.tagName === 'IFRAME' || el.tagName === 'VIDEO')) {
      var fr = rectOf(el);
      var vw0 = window.innerWidth || 1;
      var vh0 = window.innerHeight || 1;
      if (fr) {
        var visArea = Math.max(0, Math.min(fr.right, vw0) - Math.max(fr.left, 0)) *
                      Math.max(0, Math.min(fr.bottom, vh0) - Math.max(fr.top, 0));
        if (visArea >= vw0 * vh0 * 0.15) enteredFs = enterFullscreen(el);
      }
    }
    var prefix = enteredFs ? 'fs:' : '';
    ensureVisible(el);
    var r = rectOf(el);
    if (!r) {
      try { el.click(); return prefix + 'clicked'; } catch (e) { return ''; }
    }
    var vw = window.innerWidth || 1;
    var vh = window.innerHeight || 1;
    var cx = (r.left + r.right) / 2;
    var cy = (r.top + r.bottom) / 2;
    if (cx < 0 || cx > vw || cy < 0 || cy > vh) {
      try { el.click(); return prefix + 'clicked'; } catch (e) { return ''; }
    }
    var hit = null;
    try { hit = document.elementFromPoint(cx, cy); } catch (e) {}
    var okHit = false;
    if (hit) {
      if (hit === el) okHit = true;
      else if (el.contains && el.contains(hit)) okHit = true;
    }
    if (!okHit) {
      try { el.click(); return prefix + 'clicked'; } catch (e) { return ''; }
    }
    return prefix + 'tap:' + (cx / vw).toFixed(5) + ':' + (cy / vh).toFixed(5);
  }

  function setMode(mode, autoFocus) {
    MODE = (mode === 'direct') ? 'direct' : 'pointer';
    installStyle();
    ensureMenu();
    if (MODE === 'pointer') {
      clearFocus();
      return;
    }
    if (autoFocus) {
      if (!selectFirst()) {
        setTimeout(function () { if (MODE === 'direct' && (!current || !isConn(current))) selectFirst(); }, 350);
        setTimeout(function () { if (MODE === 'direct' && (!current || !isConn(current))) selectFirst(); }, 1200);
      }
    }
  }

  window.__tvNav = {
    move: move,
    activate: activate,
    scrollPage: function (dir) { return scrollPage(dir > 0 ? 1 : -1, false); },
    setMode: setMode,
    toggleFullscreen: toggleFullscreen,
    exitFullscreen: exitFullscreen,
    isFullscreen: function () { return !!fsEl; },
    getFullscreenElement: function () { return fsEl; },
    _debug: function () {
      var list = candidates();
      var summary = [];
      for (var i = 0; i < list.length; i++) {
        var r = list[i].r;
        summary.push(list[i].el.tagName + '.' + String(list[i].el.className || '').slice(0, 22) + '@' + Math.round(r.left) + ',' + Math.round(r.top) + ',' + Math.round(r.width) + 'x' + Math.round(r.height));
      }
      return { lastRect: lastRect, fullscreen: !!fsEl, current: current ? (current.tagName + '.' + String(current.className).slice(0, 40)) : null, candidates: summary };
    }
  };

  patchFrameAttrs();
  try { setInterval(watchFocus, 220); } catch (e) {}

  if (window.MutationObserver) {
    var startObserver = function () {
      patchFrameAttrs();
      if (!document.body) return;
      try {
        var obs = new MutationObserver(function () { extrasDirty = true; patchFrameAttrs(); });
        obs.observe(document.body, { childList: true, subtree: true });
      } catch (e) {}
    };
    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', startObserver);
    } else {
      startObserver();
    }
  }
})();
"""
}
