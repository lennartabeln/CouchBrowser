package de.couchbrowser.tv

/**
 * JavaScript for direct D-pad control ("direct mode").
 *
 * Injected via document-start script and additionally via evaluateJavascript.
 * Provides window.__tvNav with move(dx,dy), activate(), scrollPage(dir), setMode(mode, autoFocus).
 * Deliberately kept ES5-compatible so older WebView versions can run it too.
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

  // Page fullscreen: focused iframe/video fills the entire screen.
  var fsEl = null;
  var fsPrevStyle = null;
  var fsTabSaved = null;

  // Hides all focusable elements outside the fullscreen element from the
  // tab order so native Tab navigation only lands in the player frame
  // and does not wander through invisible elements of the main page below.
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

  // Reports the fullscreen state to the app (read by MainActivity.onConsoleMessage)
  // so pointer/key control and page fullscreen always stay in sync.
  function notifyFs(on) {
    try { console.log('__tvNavFs:' + (on ? '1' : '0')); } catch (e) {}
  }

  function now() { return Date.now(); }

  function isConn(el) {
    if (!el) return false;
    if ('isConnected' in el) return !!el.isConnected;
    return !!(document.documentElement && document.documentElement.contains(el));
  }

  // The shield wrapper patches getComputedStyle/getBoundingClientRect for page
  // scripts. Navigation uses the original functions and checks isBait/isHidden
  // itself, avoiding Proxy and selector-matching overhead on every measurement.
  function rawStyle(el) {
    try {
      var s = window.__couchShield;
      if (s && s.rawStyle) return s.rawStyle(el);
    } catch (e) {}
    try { return getComputedStyle(el); } catch (e) { return null; }
  }

  function rectOf(el) {
    try {
      var s = window.__couchShield;
      if (s && s.rawRect) {
        var raw = s.rawRect(el);
        if (raw) return raw;
      }
    } catch (e) {}
    try { return el.getBoundingClientRect(); } catch (e) { return null; }
  }

  // Cache the (live) CSSStyleDeclaration object per element. Repeated reads
  // during spatial navigation then avoid repeated style lookups.
  var styleCache = (typeof WeakMap === 'function') ? new WeakMap() : null;
  function styleOf(el) {
    if (!el) return null;
    if (styleCache) {
      var cached = null;
      try { cached = styleCache.get(el); } catch (e) {}
      if (cached) return cached;
    }
    var cs = rawStyle(el);
    if (cs && styleCache) {
      try { styleCache.set(el, cs); } catch (e) {}
    }
    return cs;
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
  // Styles and menu button
  // ---------------------------------------------------------------------------------------

  function installStyle() {
    if (styleEl && isConn(styleEl)) return;
    styleEl = document.createElement('style');
    styleEl.id = '__tv_nav_style';
    styleEl.textContent = '.__tv_focus_ring{outline:4px solid #c855e6 !important;outline-offset:3px !important;box-shadow:0 0 0 6px rgba(0,0,0,.6),0 0 18px rgba(200,85,230,.40) !important;}' +
      'html.__tv_fs_active,html.__tv_fs_active body{overflow:hidden !important;}' +
      'html.__tv_fs_active .__tv_focus_ring{outline:none !important;box-shadow:none !important;}';
    try { (document.head || document.documentElement).appendChild(styleEl); } catch (e) {}
  }

  // No floating burger menu on web pages anymore: the toolbar is opened via the
  // Menu button or the red color button.
  function ensureMenu() {
    return null;
  }

  // ---------------------------------------------------------------------------------------
  // Collect candidates
  // ---------------------------------------------------------------------------------------

  function baseElements() {
    var out = [];
    try {
      var nodes = document.querySelectorAll(BASE);
      for (var i = 0; i < nodes.length; i++) out.push(nodes[i]);
    } catch (e) {}
    return out;
  }

  function pointerExtras(baseList) {
    if (!document.body) return [];
    var t = now();
    // Pages with constant DOM mutations (video players, chat, counters) must
    // not trigger a full-document style scan on every D-pad press.
    if (lastScan > 0) {
      var age = t - lastScan;
      if (age < 700) return extras;
      if (!extrasDirty && age < 3200) return extras;
    }
    extrasDirty = false;
    lastScan = t;
    var baseSet = (typeof WeakSet === 'function') ? new WeakSet() : null;
    if (baseSet && baseList) {
      for (var bi = 0; bi < baseList.length; bi++) {
        try { baseSet.add(baseList[bi]); } catch (e) {}
      }
    }
    function insideBase(el) {
      if (baseSet) {
        var p = el;
        while (p && p !== document.body && p !== document.documentElement) {
          if (baseSet.has(p)) return true;
          p = p.parentElement;
        }
        return false;
      }
      try { return !!(el.closest && el.closest(BASE)); } catch (e) { return false; }
    }
    var found = [];
    var all;
    try { all = document.body.querySelectorAll('*'); } catch (e) { all = []; }
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      if (!el || el === menuHost) continue;
      var id = el.id || '';
      if (id === '__tv_nav_style' || id === '__tv_menu_host') continue;
      var tag = el.tagName;
      if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'LINK' || tag === 'META' ||
          tag === 'BR' || tag === 'OPTION' || tag === 'HEAD' || tag === 'TITLE' ||
          tag === 'NOSCRIPT' || tag === 'TEMPLATE' || tag === 'SOURCE' || tag === 'TRACK') continue;
      if (insideBase(el)) continue;
      var cs = rawStyle(el);
      if (!cs || cs.cursor !== 'pointer') continue;
      var p = el.parentElement;
      if (p && p !== document.body) {
        var pcs = rawStyle(p);
        if (pcs && pcs.cursor === 'pointer') continue;
      }
      found.push(el);
    }
    extras = found;
    return extras;
  }

  function collect() {
    var arr = [];
    var seen = (typeof WeakSet === 'function') ? new WeakSet() : null;
    var seenArr = [];
    function add(el) {
      if (!el) return;
      if (seen) {
        if (seen.has(el)) return;
        seen.add(el);
      } else {
        if (seenArr.indexOf(el) >= 0) return;
        seenArr.push(el);
      }
      arr.push(el);
    }
    var b = baseElements();
    for (var i = 0; i < b.length; i++) add(b[i]);
    var ex = pointerExtras(b);
    for (var j = 0; j < ex.length; j++) add(ex[j]);
    if (MODE === 'direct' && menuHost && isConn(menuHost)) add(menuHost);
    return arr;
  }

  function isElementAlive(el, r) {
    if (!isConn(el)) return false;
    if (el.disabled) return false;
    // Do not target overlays or ad/bait elements hidden by protection.
    try {
      if (window.__couchShield) {
        if (window.__couchShield.isHidden && window.__couchShield.isHidden(el)) return false;
        if (window.__couchShield.isBait && window.__couchShield.isBait(el)) return false;
      }
    } catch (e) {}
    if (!r) r = rectOf(el);
    if (!r || r.width < 4 || r.height < 4) return false;
    var cs = styleOf(el);
    if (!cs) return true;
    if (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse') return false;
    var op = parseFloat(cs.opacity);
    if (!isNaN(op) && op < 0.05) return false;
    if (el.getAttribute && el.getAttribute('aria-hidden') === 'true') return false;
    return true;
  }

  // Per-call ancestor cache: overlap containers repeat across candidates, so
  // their computed overflow and rect are resolved once per navigation update.
  function makeClipLookup() {
    var map = (typeof WeakMap === 'function') ? new WeakMap() : null;
    var keys = [];
    var vals = [];
    return function (p) {
      if (!p) return null;
      if (map) {
        var cached = map.get(p);
        if (cached !== undefined) return cached;
      } else {
        var idx = keys.indexOf(p);
        if (idx >= 0) return vals[idx];
      }
      var res = false;
      try {
        var cs = styleOf(p);
        if (cs && /(hidden|clip|auto|scroll|overlay)/.test(
            (cs.overflowY || '') + ' ' + (cs.overflowX || ''))) {
          var pr = rectOf(p);
          if (pr) res = pr;
        }
      } catch (e) {}
      if (map) {
        try { map.set(p, res); } catch (e) {}
      } else {
        keys.push(p);
        vals.push(res);
      }
      return res;
    };
  }

  function isClippedByAncestor(el, r, clipOf) {
    var p = el ? el.parentElement : null;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 60) {
      depth++;
      var pr = null;
      if (clipOf) {
        pr = clipOf(p);
      } else {
        try {
          var cs = styleOf(p);
          if (cs && /(hidden|clip|auto|scroll|overlay)/.test(
              (cs.overflowY || '') + ' ' + (cs.overflowX || ''))) {
            pr = rectOf(p);
          }
        } catch (e) {}
      }
      if (pr) {
        var w = Math.min(r.right, pr.right) - Math.max(r.left, pr.left);
        var h = Math.min(r.bottom, pr.bottom) - Math.max(r.top, pr.top);
        if (w < 4 || h < 4) return true;
      }
      p = p.parentElement;
    }
    return false;
  }

  function isCandidateVisible(el) {
    var r = rectOf(el);
    if (!r || r.width < 4 || r.height < 4) return false;
    var vw = window.innerWidth || 0;
    var vh = window.innerHeight || 0;
    if (vw <= 0 || vh <= 0) return false;
    var overlapW = Math.min(r.right, vw) - Math.max(r.left, 0);
    var overlapH = Math.min(r.bottom, vh) - Math.max(r.top, 0);
    if (overlapW < 4 || overlapH < 4) return false;
    if (!isElementAlive(el, r)) return false;
    if (isClippedByAncestor(el, r)) return false;
    return true;
  }

  function candidates() {
    var els = collect();
    var out = [];
    var vw = window.innerWidth || 0;
    var vh = window.innerHeight || 0;
    if (vw <= 0 || vh <= 0) return out;
    var clipOf = makeClipLookup();
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      // Cheap geometry filter first; style/shield checks only for on-screen elements.
      var r = rectOf(el);
      if (!r || r.width < 4 || r.height < 4) continue;
      var overlapW = Math.min(r.right, vw) - Math.max(r.left, 0);
      var overlapH = Math.min(r.bottom, vh) - Math.max(r.top, 0);
      if (overlapW < 4 || overlapH < 4) continue;
      if (!isElementAlive(el, r)) continue;
      if (isClippedByAncestor(el, r, clipOf)) continue;
      out.push({ el: el, r: r });
    }
    return out;
  }

  // ---------------------------------------------------------------------------------------
  // Selection and focus ring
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
    // Scroll only the nearest scrollable ancestor(s) that actually clip the
    // element instead of scrollIntoView() moving the whole page behind a menu.
    var p = el.parentElement;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 60) {
      depth++;
      try {
        var cs = styleOf(p);
        if (cs && /(auto|scroll|overlay)/.test(cs.overflowY)) {
          var pr = rectOf(p);
          if (r.top < pr.top + 6 || r.bottom > pr.bottom - 6) {
            var target = p.scrollTop + ((r.top + r.bottom) / 2 - (pr.top + pr.bottom) / 2);
            var max = Math.max(0, p.scrollHeight - p.clientHeight);
            target = Math.max(0, Math.min(max, target));
            try { p.scrollTo({ top: target, behavior: 'instant' }); }
            catch (e1) { try { p.scrollTop = target; } catch (e2) {} }
            r = rectOf(el) || r;
          }
        }
      } catch (e) {}
      p = p.parentElement;
    }
    var vw = window.innerWidth || 0;
    var vh = window.innerHeight || 0;
    var topLimit = 54;
    var bottomLimit = vh - 20;
    var leftLimit = 8;
    var rightLimit = vw - 8;
    if (r.top < topLimit || r.bottom > bottomLimit || r.left < leftLimit || r.right > rightLimit) {
      // Fixed overlays (menus, dialogs) do not move with the page scroll.
      var fixed = false;
      var a = el;
      var d = 0;
      while (a && a !== document.body && a !== document.documentElement && d < 40) {
        d++;
        try {
          var acs = styleOf(a);
          if (acs && acs.position === 'fixed') { fixed = true; break; }
        } catch (e) {}
        a = a.parentElement;
      }
      if (fixed) return;
      var sy = window.scrollY || window.pageYOffset || 0;
      var sx = window.scrollX || window.pageXOffset || 0;
      if (r.top < topLimit) sy += r.top - topLimit;
      else if (r.bottom > bottomLimit) sy += r.bottom - bottomLimit;
      if (r.left < leftLimit) sx += r.left - leftLimit;
      else if (r.right > rightLimit) sx += r.right - rightLimit;
      try { window.scrollTo({ top: sy, left: sx, behavior: 'instant' }); }
      catch (e3) { try { window.scrollTo(sx, sy); } catch (e4) {} }
    }
  }

  function select(el, shouldFocus) {
    if (!el) return;
    if (current && current !== el) clearRing(current);
    var willFocus = shouldFocus !== false && el !== menuHost && !isEditable(el);
    try {
      var ae = document.activeElement;
      // If the new target is not actually focused (editable fields, menuHost,
      // auto-focus), blur the previous element so stale :focus styles and
      // pseudo-elements (e.g. bookmark tiles) do not stay highlighted.
      if (ae && ae !== el && ae !== document.body && ae !== document.documentElement &&
          ae.blur && (isEditable(ae) || !willFocus)) {
        ae.blur();
      }
    } catch (e) {}
    current = el;
    setRing(el);
    if (willFocus) {
      try { el.focus({ preventScroll: true }); } catch (e) { try { el.focus(); } catch (e2) {} }
    }
    ensureVisible(el);
    // Remember only after scrolling so coordinates match the current viewport position.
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

  // iframes do not visibly draw the outline ring over their content in WebView.
  // Therefore a separate frame is layered on top when an iframe is focused.
  var frameBox = null;

  function ensureFrameBox() {
    if (frameBox && isConn(frameBox)) return frameBox;
    try {
      frameBox = document.createElement('div');
      frameBox.id = '__tv_frame_box';
      frameBox.style.cssText = 'position:fixed !important;display:none;box-sizing:border-box !important;margin:0 !important;padding:0 !important;border:4px solid #c855e6 !important;border-radius:6px !important;box-shadow:0 0 0 2px rgba(0,0,0,.65),0 0 18px rgba(200,85,230,.40) !important;pointer-events:none !important;z-index:2147483646 !important;background:transparent !important;';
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
  // Page fullscreen for iframes and videos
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
    // Put focus unambiguously on the fullscreen element so OK never activates an
    // element of the main page underneath.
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

  // Generically grant iframes fullscreen/autoplay permissions so the fullscreen
  // button of an embedded player works as well.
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
      // In page fullscreen the focused iframe remains active so the bridge
      // keeps routing its commands there after a pointer/direct switch.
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
    // Pages can mark a preferred initial focus target (e.g. the home address line)
    // so decorative links above it are not focused first.
    for (var j = 0; j < pool.length; j++) {
      var preferred = pool[j].el;
      try {
        if (preferred.hasAttribute && preferred.hasAttribute('data-tv-first-focus')) {
          select(preferred, false);
          return true;
        }
      } catch (e) {}
    }
    var sorted = readingOrder(pool);
    select(sorted[0].el, false);
    return true;
  }

  function selectNearestCenter(container) {
    var list = candidates();
    if (!list.length) return false;
    var pool = [];
    for (var i = 0; i < list.length; i++) {
      if (list[i].el === menuHost) continue;
      if (container) {
        try { if (!container.contains(list[i].el)) continue; } catch (e) { continue; }
      }
      pool.push(list[i]);
    }
    if (!pool.length) {
      if (container) return false;
      pool = list;
    }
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
  // Focus recovery when the focused element disappears/is hidden
  // (e.g. the page's play button is replaced by the player iframe after a click).
  // ---------------------------------------------------------------------------------------

  /** Last known position of the focused element, converted to the current scroll position. */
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
   * Selects the best replacement candidate for a vanished element: prefers whatever covers
   * the old position (e.g. iframe in place of the play button), otherwise the nearest element.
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

  /** Called periodically: reacts when the focused element became invisible/removed. */
  function watchFocus() {
    if (fsEl) {
      // Fullscreen element was removed/replaced by the page: cleanly exit fullscreen.
      if (!isConn(fsEl)) exitFullscreen();
      watchMisses = 0;
      return;
    }
    updateFrameBox();
    if (MODE !== 'direct') { watchMisses = 0; return; }
    if (!current) { watchMisses = 0; return; }
    if (isElementAlive(current)) { watchMisses = 0; return; }
    watchMisses++;
    // Wait a few cycles so brief animations/layout changes do not cause a focus jump.
    if (watchMisses < 3) return;
    watchMisses = 0;
    var old = current;
    var rep = pickReplacement(candidates());
    try { clearRing(old); } catch (e) {}
    current = null;
    if (rep) select(rep.el);
  }

  // ---------------------------------------------------------------------------------------
  // Spatial navigation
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
        var cs = styleOf(p);
        if (cs && /(auto|scroll|overlay)/.test(cs.overflowY) && p.scrollHeight > p.clientHeight + 4) return p;
      } catch (e) {}
      p = p.parentElement;
    }
    return null;
  }

  function isScrollableY(el) {
    if (!el) return false;
    try {
      var cs = styleOf(el);
      if (!cs || !/(auto|scroll|overlay)/.test(cs.overflowY)) return false;
      return el.scrollHeight > el.clientHeight + 2;
    } catch (e) { return false; }
  }

  function isScrollableX(el) {
    if (!el) return false;
    try {
      var cs = styleOf(el);
      if (!cs || !/(auto|scroll|overlay)/.test(cs.overflowX)) return false;
      return el.scrollWidth > el.clientWidth + 2;
    } catch (e) { return false; }
  }

  function isOverlayLike(el) {
    if (!el) return false;
    try {
      var cs = styleOf(el);
      if (!cs) return false;
      if (cs.position === 'fixed') return true;
      if (cs.position === 'absolute') {
        var r = rectOf(el);
        var vw = window.innerWidth || 1;
        var vh = window.innerHeight || 1;
        if (r && r.width > 0 && r.height > 0 &&
            (r.width * r.height) < vw * vh * 0.9) return true;
      }
    } catch (e) {}
    return false;
  }

  /**
   * Finds the menu/list/dialog/scrollable context around the focused element.
   * Navigation prefers items inside this context so an open menu or long list
   * scrolls itself instead of jumping to unrelated elements of the page behind.
   */
  function focusScope(el, list) {
    if (!el) return null;
    var node = el.parentElement;
    var depth = 0;
    var listFallback = null;
    while (node && node !== document.body && node !== document.documentElement && depth < 80) {
      depth++;
      var strictRole = false;
      var listLike = false;
      try {
        var role = (node.getAttribute('role') || '').toLowerCase();
        var tag = node.tagName;
        if (role === 'menu' || role === 'listbox' || role === 'dialog' ||
            role === 'alertdialog' || role === 'tree' || role === 'tablist') {
          strictRole = true;
        }
        if (node.getAttribute('aria-modal') === 'true' || tag === 'DIALOG') strictRole = true;
        if (tag === 'UL' || tag === 'OL' || tag === 'NAV') listLike = true;
      } catch (e) {}
      var scrollable = isScrollableY(node) || isScrollableX(node);
      var overlay = isOverlayLike(node);
      if (strictRole || scrollable || listLike) {
        var count = 0;
        for (var i = 0; i < list.length; i++) {
          try { if (node.contains(list[i].el)) count++; } catch (e2) {}
          if (count >= 2) break;
        }
        if (count >= 2) {
          // Prefer a real scrollable/modal container over nested <ul>/<nav>
          // wrappers, so the whole menu scrolls and keeps focus inside.
          if (strictRole || scrollable) {
            return { el: node, strict: strictRole || overlay };
          }
          if (overlay) {
            return { el: node, strict: true };
          }
          // Plain nested list: keep looking for a surrounding scrollable menu
          // wrapper, falling back to the outermost list if there is none.
          listFallback = { el: node, strict: false };
        }
      }
      node = node.parentElement;
    }
    return listFallback;
  }

  /** Finds an open popup menu controlled by/sibling to a trigger button (e.g. "On this page"). */
  function openPopupScope(el, list) {
    if (!el) return null;
    var wrapper = el.parentElement;
    var depth = 0;
    while (wrapper && wrapper !== document.body && wrapper !== document.documentElement && depth < 4) {
      depth++;
      var children = wrapper.children || [];
      for (var i = 0; i < children.length; i++) {
        var child = children[i];
        if (!child || child === el || (child.contains && child.contains(el))) continue;
        if (!isOverlayLike(child)) continue;
        if (!(isScrollableY(child) || isScrollableX(child))) continue;
        var count = 0;
        for (var j = 0; j < list.length; j++) {
          try { if (child.contains(list[j].el)) count++; } catch (e) {}
          if (count >= 2) break;
        }
        if (count >= 2) return { el: child, strict: true };
      }
      wrapper = wrapper.parentElement;
    }
    return null;
  }

  function candidatesIn(scope, list) {
    var out = [];
    if (!scope) return out;
    for (var i = 0; i < list.length; i++) {
      var el = list[i].el;
      if (el === current) continue;
      try { if (scope.contains(el)) out.push(list[i]); } catch (e) {}
    }
    return out;
  }

  function canScroll(el, dir) {
    if (!el) return false;
    var max = el.scrollHeight - el.clientHeight;
    if (max <= 1) return false;
    return dir > 0 ? el.scrollTop < max - 1 : el.scrollTop > 1;
  }

  function scrollElementBy(el, dir, amount) {
    if (!el) return false;
    var before = el.scrollTop;
    var delta = dir * amount;
    try { el.scrollBy({ top: delta, behavior: 'instant' }); }
    catch (e) { try { el.scrollTop = before + delta; } catch (e2) {} }
    return Math.abs(el.scrollTop - before) > 1;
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
    var list = candidates();
    var scope = current ? focusScope(current, list) : null;
    var anc = current ? scrollableAncestor(current) : null;
    if (!anc && scope && isScrollableY(scope.el)) anc = scope.el;
    if (scope && scope.strict && anc && !scope.el.contains(anc)) anc = null;
    if (anc) {
      var before = anc.scrollTop;
      try { anc.scrollBy({ top: delta, behavior: 'instant' }); }
      catch (e) { try { anc.scrollTop = before + delta; } catch (e2) {} }
      scrolled = Math.abs(anc.scrollTop - before) > 2;
    }
    if (!scrolled && (!scope || !scope.strict)) scrolled = doWindowScroll(delta);
    if (!scrolled) return false;
    if (scope) {
      if (selectNearestCenter(scope.el)) return true;
      return true;
    }
    if (selectNearestCenter()) return true;
    clearFocus();
    return true;
  }

  /**
   * Pointer mode scroll: scroll the scrollable element under the pointer (menu,
   * popup, list, ...) first; only fall back to the whole page when there is none.
   */
  function scrollableNodeAtPoint(x, y, dir, includeBlocked, overlayOnly) {
    var els = [];
    try {
      if (document.elementsFromPoint) els = document.elementsFromPoint(x, y) || [];
      else {
        var e = document.elementFromPoint(x, y);
        if (e) els = [e];
      }
    } catch (e) { els = []; }
    for (var i = 0; i < els.length; i++) {
      var node = els[i];
      while (node && node !== document.body && node !== document.documentElement) {
        if (node.nodeType === 1) {
          try {
            var cs = styleOf(node);
            if (cs && /(auto|scroll|overlay)/.test(cs.overflowY) &&
                node.scrollHeight > node.clientHeight + 2) {
              var max = node.scrollHeight - node.clientHeight;
              var can = dir > 0 ? node.scrollTop < max - 1 : node.scrollTop > 1;
              if ((can || includeBlocked) && (!overlayOnly || isOverlayLike(node))) {
                return node;
              }
            }
          } catch (e2) {}
        }
        node = node.parentElement;
      }
    }
    return null;
  }

  function scrollTargetAt(x, y, dir) {
    var target = scrollableNodeAtPoint(x, y, dir, false, false);
    if (target) return target;
    // Popup menus often end a few pixels above the screen edge while the pointer
    // reaches the very edge: probe nearby vertical positions to find that menu.
    var vh = window.innerHeight || 0;
    var offsets = [-8, 8, -16, 16, -24, 24, -32, 32, -48, 48, -64, 64, -96, 96, -128, 128];
    for (var i = 0; i < offsets.length; i++) {
      var py = y + offsets[i];
      if (py < 0 || py > vh) continue;
      target = scrollableNodeAtPoint(x, py, dir, false, false);
      if (target) return target;
    }
    // At the end of an overlay menu/list, keep scrolling contained inside it
    // instead of moving the page behind the open menu.
    target = scrollableNodeAtPoint(x, y, dir, true, true);
    if (target) return target;
    for (var j = 0; j < offsets.length; j++) {
      var py2 = y + offsets[j];
      if (py2 < 0 || py2 > vh) continue;
      target = scrollableNodeAtPoint(x, py2, dir, true, true);
      if (target) return target;
    }
    return null;
  }

  function scrollAtPoint(fx, fy, dir) {
    dir = dir > 0 ? 1 : -1;
    var vw = window.innerWidth || 0;
    var vh = window.innerHeight || 0;
    if (vw <= 0 || vh <= 0) return false;
    var x = Math.max(0, Math.min(vw, fx * vw));
    var y = Math.max(0, Math.min(vh, fy * vh));
    var pageDelta = dir * 120;
    var target = scrollTargetAt(x, y, dir);
    if (target) {
      var step = Math.max(48, Math.min(96, Math.round((target.clientHeight || 320) * 0.22)));
      var delta = dir * step;
      var before = target.scrollTop;
      try { target.scrollBy({ top: delta, behavior: 'instant' }); }
      catch (e) { try { target.scrollTop = before + delta; } catch (e2) {} }
      if (Math.abs(target.scrollTop - before) > 1) return true;
      // Custom scroll containers may only react to wheel events.
      try {
        var ev = new WheelEvent('wheel', {
          deltaY: delta, deltaMode: 0, bubbles: true, cancelable: true, view: window
        });
        target.dispatchEvent(ev);
        return true;
      } catch (e3) {}
    }
    return doWindowScroll(pageDelta);
  }

  // ---------------------------------------------------------------------------------------
  // Public API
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
      // Focused element was removed/replaced (e.g. play button -> iframe): continue from the
      // last position in the pressed direction instead of restarting at the top left.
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
    var scope = focusScope(current, list);
    if (!scope && dir === 'down') scope = openPopupScope(current, list);
    if (scope) {
      var scoped = candidatesIn(scope.el, list);
      var bestScoped = pickInDirection(curRect, scoped, dir);
      if (bestScoped) { select(bestScoped.el); return true; }
      if (dir === 'down' || dir === 'up') {
        var dirInt = dir === 'down' ? 1 : -1;
        var scrollTarget = null;
        if (isScrollableY(scope.el)) {
          scrollTarget = scope.el;
        } else {
          var anc = scrollableAncestor(current);
          if (anc && (!scope.strict || scope.el.contains(anc))) scrollTarget = anc;
        }
        if (scrollTarget && canScroll(scrollTarget, dirInt)) {
          var step = Math.max(48, Math.min(120,
            Math.round((scrollTarget.clientHeight || 320) * 0.22)));
          if (scrollElementBy(scrollTarget, dirInt, step)) {
            var updated = candidates();
            var curR2 = rectOf(current) || curRect;
            var scoped2 = candidatesIn(scope.el, updated);
            var next2 = pickInDirection(curR2, scoped2, dir);
            if (next2) { select(next2.el); return true; }
            return true;
          }
        }
      }
      if (scope.strict) return true;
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
    // In page fullscreen the fullscreen element is always the target (never an element of
    // the main page underneath): tap the center.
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
      // Element vanished/hidden (e.g. play button -> loaded player iframe):
      // adopt the replacement at the last position and tap it directly.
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
    // Show large iframes/videos (e.g. player) full screen immediately on activation.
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
    scrollAtPoint: scrollAtPoint,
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
      var framePatchScheduled = false;
      try {
        var obs = new MutationObserver(function () {
          extrasDirty = true;
          if (framePatchScheduled) return;
          framePatchScheduled = true;
          setTimeout(function () {
            framePatchScheduled = false;
            patchFrameAttrs();
          }, 200);
        });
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
