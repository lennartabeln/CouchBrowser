package de.couchbrowser.tv

/**
 * JavaScript for direct D-pad control ("direct mode").
 *
 * Injected via document-start script and additionally via evaluateJavascript.
 * Provides window.__tvNav with move(dx,dy), activate(), scrollPage(dir), setMode(mode, autoFocus).
 * Deliberately kept ES5-compatible so older WebView versions can run it too.
 */
internal object NavScript {

    private const val JS_PART1 = """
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

  // No floating burger menu on web pages anymore: the toolbar is opened via
  // holding Back or the red color button.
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
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        out.push(el);
        // Some card layouts have an outer <a href> with a 0x0 box while the
        // actual visible title/image is an absolutely positioned descendant.
        // Expose that visible content as the focus/tap target so the card row
        // stays reachable.
        if (el.tagName === 'A' && el.getAttribute && el.getAttribute('href')) {
          var ar = rectOf(el);
          if (!ar || ar.width < 4 || ar.height < 4) {
            try {
              var descNodes = el.querySelectorAll('h1,h2,h3,h4,h5,h6,span,p,img');
              for (var j = 0; j < descNodes.length; j++) {
                var dr = rectOf(descNodes[j]);
                if (dr && dr.width >= 4 && dr.height >= 4) {
                  out.push(descNodes[j]);
                  break;
                }
              }
            } catch (eDesc) {}
          }
        }
      }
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

  function isNodeHiddenByStyle(node) {
    if (!node) return false;
    try {
      var cs = styleOf(node);
      if (cs) {
        if (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse') return true;
        var op = parseFloat(cs.opacity);
        if (!isNaN(op) && op < 0.05) return true;
      }
      if (node.inert) return true;
      // Note: aria-hidden is intentionally not treated as hidden for ancestors.
      // Several sites leave aria-hidden="true" on visually open menus/dropdowns,
      // so rejecting those ancestors makes visible menu entries unreachable.
    } catch (e) {}
    return false;
  }

  function makeHiddenLookup() {
    if (typeof WeakMap !== 'function') return null;
    var map = new WeakMap();
    return function (node) {
      if (!node) return false;
      var cached = null;
      try { cached = map.get(node); } catch (e) {}
      if (cached !== undefined) return cached;
      var hidden = isNodeHiddenByStyle(node);
      try { map.set(node, hidden); } catch (e) {}
      return hidden;
    };
  }

  function hasHiddenAncestor(el, hiddenOf) {
    var p = el ? el.parentElement : null;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 40) {
      depth++;
      var hidden = hiddenOf ? hiddenOf(p) : isNodeHiddenByStyle(p);
      if (hidden) return true;
      p = p.parentElement;
    }
    return false;
  }

  function isElementAlive(el, r, hiddenOf) {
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
    try {
      var cp = cs.clipPath || '';
      if (cp && cp !== 'none' && /inset\(\s*(5\d|100)%/.test(cp)) return false;
      var cl = cs.clip || '';
      if (cl && /^rect\(\s*0(?:px)?[\s,]+0(?:px)?[\s,]+0(?:px)?[\s,]+0(?:px)?\s*\)$/.test(cl)) return false;
    } catch (eClip) {}
    if (el.getAttribute && el.getAttribute('aria-hidden') === 'true') return false;
    if (hasHiddenAncestor(el, hiddenOf)) return false;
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
    var hiddenOf = makeHiddenLookup();
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      // Cheap geometry filter first; style/shield checks only for on-screen elements.
      var r = rectOf(el);
      if (!r || r.width < 4 || r.height < 4) continue;
      var overlapW = Math.min(r.right, vw) - Math.max(r.left, 0);
      var overlapH = Math.min(r.bottom, vh) - Math.max(r.top, 0);
      if (overlapW < 4 || overlapH < 4) continue;
      if (!isElementAlive(el, r, hiddenOf)) continue;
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

  function hasHorizontalClipAncestor(el) {
    var p = el ? el.parentElement : null;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 40) {
      depth++;
      try {
        var cs = styleOf(p);
        if (cs && /(hidden|clip|auto|scroll|overlay)/.test(cs.overflowX || '') &&
            p.scrollWidth > p.clientWidth + 2) return true;
      } catch (e) {}
      p = p.parentElement;
    }
    return false;
  }

  function isFixedElement(el) {
    var p = el;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 40) {
      depth++;
      try {
        var cs = styleOf(p);
        if (cs && cs.position === 'fixed') return true;
      } catch (e) {}
      p = p.parentElement;
    }
    return false;
  }

  function fixedContainerOf(el) {
    var p = el;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 40) {
      depth++;
      try {
        var cs = styleOf(p);
        if (cs && cs.position === 'fixed') return p;
      } catch (e) {}
      p = p.parentElement;
    }
    return null;
  }

  function isInHeaderLike(el) {
    var p = el;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 20) {
      depth++;
      if (isHeaderLike(p)) return true;
      p = p.parentElement;
    }
    return false;
  }

  // Small fixed widgets (chat bubble, back-to-top button, ...) float above the
  // page instead of being part of its flow. They must not become vertical
  // navigation targets or intercept D-pad Down between rows.
  function isFloatingFixed(el) {
    if (!el) return false;
    var fc = fixedContainerOf(el);
    if (!fc || isInHeaderLike(el)) return false;
    try {
      var r = rectOf(fc);
      var vw = window.innerWidth || 1;
      var vh = window.innerHeight || 1;
      if (!r) return false;
      return r.width * r.height < vw * vh * 0.05;
    } catch (e) { return false; }
  }

  function excludeFloatingFixed(arr) {
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      if (!isFloatingFixed(arr[i].el)) out.push(arr[i]);
    }
    return out;
  }

  // Vertical movement goes to another row, never sideways to an element that
  // lives in the same vertical band (e.g. carousel arrow buttons beside cards).
  function excludeSameVerticalBand(arr, dir, curRect) {
    if (!curRect || (dir !== 'up' && dir !== 'down')) return arr;
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      var c = arr[i];
      var r = c.r || rectOf(c.el);
      if (!r) continue;
      var overlap = overlapLen(curRect.top, curRect.bottom, r.top, r.bottom);
      if (overlap > 2) continue;
      out.push(c);
    }
    return out;
  }

  function hasFixedAncestor(el) {
    var p = el ? el.parentElement : null;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 40) {
      depth++;
      try {
        var cs = styleOf(p);
        if (cs && cs.position === 'fixed') return true;
      } catch (e) {}
      p = p.parentElement;
    }
    return false;
  }

  function ensureVisible(el) {
    var r = rectOf(el);
    if (!r) return;
    // Scroll enclosing scroll containers (vertical and horizontal) only as
    // needed, instead of scrollIntoView() moving the page behind a menu.
    var p = el.parentElement;
    var depth = 0;
    while (p && p !== document.body && p !== document.documentElement && depth < 60) {
      depth++;
      try {
        var cs = styleOf(p);
        if (!cs) { p = p.parentElement; continue; }
        if (/(auto|scroll|overlay)/.test(cs.overflowY || '')) {
          var pr = rectOf(p);
          if (pr && (r.top < pr.top + 12 || r.bottom > pr.bottom - 12)) {
            var target = p.scrollTop + ((r.top + r.bottom) / 2 - (pr.top + pr.bottom) / 2);
            var max = Math.max(0, p.scrollHeight - p.clientHeight);
            target = Math.max(0, Math.min(max, target));
            try { p.scrollTo({ top: target, behavior: 'instant' }); }
            catch (e1) { try { p.scrollTop = target; } catch (e2) {} }
            r = rectOf(el) || r;
          }
        }
        if (/(auto|scroll|overlay)/.test(cs.overflowX || '')) {
          var prx = rectOf(p);
          if (prx && (r.left < prx.left + 12 || r.right > prx.right - 12)) {
            var tx = p.scrollLeft + ((r.left + r.right) / 2 - (prx.left + prx.right) / 2);
            var maxx = Math.max(0, p.scrollWidth - p.clientWidth);
            tx = Math.max(0, Math.min(maxx, tx));
            try { p.scrollTo({ left: tx, behavior: 'instant' }); }
            catch (e3) { try { p.scrollLeft = tx; } catch (e4) {} }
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
    var needY = r.top < topLimit || r.bottom > bottomLimit;
    var needX = !hasHorizontalClipAncestor(el) && (r.left < 12 || r.right > vw - 12);
    if (!needY && !needX) return;
    // Fixed overlays (menus, dialogs) do not move with the page scroll.
    if (isFixedElement(el)) return;
    var sy = window.scrollY || window.pageYOffset || 0;
    var sx = window.scrollX || window.pageXOffset || 0;
    if (needY) {
      if (r.top < topLimit) sy += r.top - topLimit;
      else sy += r.bottom - bottomLimit;
    }
    if (needX) {
      if (r.left < 12) sx += r.left - 12;
      else sx += r.right - (vw - 12);
    }
    try { window.scrollTo({ top: sy, left: sx, behavior: 'instant' }); }
    catch (e5) { try { window.scrollTo(sx, sy); } catch (e6) {} }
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
      if (ae && ae.blur) {
        if (!willFocus && ae === el) {
          ae.blur();
        } else if (ae !== el && ae !== document.body && ae !== document.documentElement &&
            (isEditable(ae) || !willFocus)) {
          ae.blur();
        }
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

  var focusBox = null;

  function ensureFocusBox() {
    if (focusBox && isConn(focusBox)) return focusBox;
    try {
      focusBox = document.createElement('div');
      focusBox.id = '__tv_focus_box';
      focusBox.style.cssText = 'position:fixed !important;display:none;box-sizing:border-box !important;margin:0 !important;padding:0 !important;border:4px solid #c855e6 !important;border-radius:6px !important;box-shadow:0 0 18px rgba(200,85,230,.40) !important;pointer-events:none !important;z-index:2147483645 !important;background:transparent !important;';
      (document.documentElement || document.body).appendChild(focusBox);
    } catch (e) { focusBox = null; }
    return focusBox;
  }

  // The outline is painted as a fixed overlay so ancestors with overflow:hidden
  // (carousels, cards, scroll areas) cannot clip the pink ring.
  function updateFocusBox() {
    var show = false;
    var r = null;
    if (!fsEl && MODE === 'direct' && current && isConn(current) && current.tagName !== 'IFRAME') {
      r = rectOf(current);
      if (r && r.width >= 4 && r.height >= 4) show = true;
    }
    var box = (focusBox && isConn(focusBox)) ? focusBox : (show ? ensureFocusBox() : null);
    if (!box) return;
    if (!show) {
      if (box.style.display !== 'none') box.style.display = 'none';
      return;
    }
    var pad = 7;
    var bx = r.left - pad;
    var by = r.top - pad;
    var bw = r.width + pad * 2;
    var bh = r.height + pad * 2;
    var vw = window.innerWidth || 0;
    var vh = window.innerHeight || 0;
    if (vw > 0 && bw <= vw) {
      if (bx < 0) bx = 0;
      else if (bx + bw > vw) bx = vw - bw;
    }
    if (vh > 0 && bh <= vh) {
      if (by < 0) by = 0;
      else if (by + bh > vh) by = vh - bh;
    }
    box.style.display = 'block';
    box.style.left = bx + 'px';
    box.style.top = by + 'px';
    box.style.width = bw + 'px';
    box.style.height = bh + 'px';
    var radius = 7;
    try {
      var cs = styleOf(current);
      if (cs) {
        var br = parseFloat(cs.borderTopLeftRadius);
        if (!isNaN(br)) radius = Math.min(br + pad, Math.min(r.width, r.height) / 2 + pad);
      }
    } catch (e) {}
    box.style.borderRadius = radius + 'px';
  }

  function updateFrameBox() {
    updateFocusBox();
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
      if (isFloatingFixed(list[i].el)) continue;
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
    if (!best) return false;
    var car = findCarousel(best.el, pool);
    if (car) {
      var front = firstCandidateInCarousel(car, pool);
      if (front) { select(front.el, false); return true; }
    }
    select(best.el, false);
    return true;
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

"""

    private const val JS_PART2 = """  // ---------------------------------------------------------------------------------------
  // Spatial navigation
  // ---------------------------------------------------------------------------------------

  function overlapLen(a1, a2, b1, b2) {
    return Math.max(0, Math.min(a2, b2) - Math.max(a1, b1));
  }

  function pickInDirection(curRect, list, dir) {
    var cx = (curRect.left + curRect.right) / 2;
    var cy = (curRect.top + curRect.bottom) / 2;
    var horizontal = dir === 'left' || dir === 'right';
    var curH = Math.max(1, curRect.bottom - curRect.top);
    var best = null;
    var bestScore = Infinity;
    var near = null;
    var nearScore = Infinity;
    for (var i = 0; i < list.length; i++) {
      var c = list[i];
      var r = c.r;
      var x = (r.left + r.right) / 2;
      var y = (r.top + r.bottom) / 2;
      if (horizontal) {
        if (dir === 'right' ? (x <= cx + 3) : (x >= cx - 3)) continue;
        var primary = Math.abs(x - cx);
        var h = Math.max(1, r.bottom - r.top);
        var ov = overlapLen(curRect.top, curRect.bottom, r.top, r.bottom);
        var dy = Math.abs(y - cy);
        var tol = Math.max(8, Math.min(curH, h) * 0.4);
        var sameRow = ov > 0 || dy <= tol;
        var score = primary + (ov > 0 ? 0 : dy * 0.5);
        if (sameRow) {
          if (score < bestScore) { bestScore = score; best = c; }
        } else if (dy <= Math.max(curH, h) * 1.6) {
          if (score < nearScore) { nearScore = score; near = c; }
        }
        continue;
      }
      var primaryV, secondaryV;
      if (dir === 'down') {
        if (y <= cy + 3) continue;
        primaryV = Math.max(0, y - cy);
        secondaryV = overlapLen(curRect.left, curRect.right, r.left, r.right) > 0 ? 0 : Math.abs(x - cx);
      } else {
        if (y >= cy - 3) continue;
        primaryV = Math.max(0, cy - y);
        secondaryV = overlapLen(curRect.left, curRect.right, r.left, r.right) > 0 ? 0 : Math.abs(x - cx);
      }
      var scoreV = primaryV + secondaryV * 2.4;
      if (scoreV < bestScore) { bestScore = scoreV; best = c; }
    }
    if (horizontal) return best || near;
    return best;
  }

  // ---------------------------------------------------------------------------------------
  // Scrolling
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

  // ---------------------------------------------------------------------------------------
  // Scopes, popups, headers
  // ---------------------------------------------------------------------------------------

  function isBlockedPopupCandidate(el) {
    if (!el) return false;
    var node = el;
    var depth = 0;
    while (node && node !== document.body && node !== document.documentElement && depth < 16) {
      try {
        var role = (node.getAttribute && node.getAttribute('role') || '').toLowerCase();
        var tag = (node.tagName || '').toUpperCase();
        if (tag === 'DIALOG' || role === 'dialog' || role === 'alertdialog' ||
            role === 'menu' || role === 'listbox' || node.getAttribute('aria-modal') === 'true') {
          return true;
        }
      } catch (e) {}
      node = node.parentElement;
      depth++;
    }
    return false;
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

  function isStrictScopeNode(node) {
    if (!node) return false;
    try {
      var role = (node.getAttribute && node.getAttribute('role') || '').toLowerCase();
      var tag = (node.tagName || '').toUpperCase();
      return tag === 'DIALOG' || role === 'dialog' || role === 'alertdialog' ||
        role === 'menu' || role === 'listbox' || role === 'tree' ||
        (node.getAttribute && node.getAttribute('aria-modal') === 'true');
    } catch (e) {}
    return false;
  }

  function isListLikeNode(node) {
    if (!node) return false;
    try {
      var tag = (node.tagName || '').toUpperCase();
      var role = (node.getAttribute && node.getAttribute('role') || '').toLowerCase();
      return tag === 'UL' || tag === 'OL' || tag === 'NAV' || role === 'tablist';
    } catch (e) {}
    return false;
  }

  function countCandidatesIn(container, list, max) {
    if (!container || !list) return 0;
    var n = 0;
    for (var i = 0; i < list.length; i++) {
      try {
        if (container.contains(list[i].el)) {
          n++;
          if (n >= max) break;
        }
      } catch (e) {}
    }
    return n;
  }

  function isHeaderLike(el) {
    if (!el) return false;
    try {
      var tag = (el.tagName || '').toUpperCase();
      var role = (el.getAttribute && el.getAttribute('role') || '').toLowerCase();
      var cs = styleOf(el);
      var r = rectOf(el);
      var position = cs ? cs.position : '';
      var vh = window.innerHeight || 800;
      var topLike = r && r.top <= 8 && r.bottom < vh * 0.5 && r.height < vh * 0.4;
      return tag === 'HEADER' || role === 'banner' ||
        ((position === 'fixed' || position === 'sticky') && topLike);
    } catch (e) {}
    return false;
  }

  function makeHeaderLookup() {
    var map = (typeof WeakMap === 'function') ? new WeakMap() : null;
    var keys = [];
    var vals = [];
    function compute(el) {
      var node = el;
      var depth = 0;
      while (node && node !== document.body && node !== document.documentElement && depth < 60) {
        if (isHeaderLike(node)) return true;
        node = node.parentElement;
        depth++;
      }
      return false;
    }
    return function (el) {
      if (!el) return false;
      if (map) {
        var cached = null;
        try { cached = map.get(el); } catch (e) {}
        if (cached !== undefined) return cached;
        var res = compute(el);
        try { map.set(el, res); } catch (e2) {}
        return res;
      }
      var idx = keys.indexOf(el);
      if (idx >= 0) return vals[idx];
      var result = compute(el);
      keys.push(el);
      vals.push(result);
      return result;
    };
  }

  function isAtNavigationTop() {
    var se = document.scrollingElement || document.documentElement;
    var docTop = 0;
    try {
      docTop = window.scrollY || window.pageYOffset || (se ? se.scrollTop : 0) || 0;
    } catch (e) {}
    if (docTop > 2) return false;
    var node = current ? scrollableAncestor(current) : null;
    if (node) {
      try { if (node.scrollTop > 2) return false; } catch (e) {}
    }
    return true;
  }

  function isSwiperControl(el, car) {
    return !!(el && car && car.kind === 'swiper' && car.el && car.el.contains &&
      car.el.contains(el) && !carouselSlideOf(el));
  }

  function isFadeSwiper(car) {
    try {
      return !!(car && car.kind === 'swiper' && car.swiper && car.swiper.params &&
        car.swiper.params.effect === 'fade');
    } catch (e) {}
    return false;
  }

  /**
   * Finds the navigation context around the focused element.
   * - strict scopes (dialogs/menus) trap focus.
   * - loose scopes (lists, scroll areas, carousels) are preferred until they
   *   have no candidate and cannot scroll further in that direction.
   */
  function findScope(el, list) {
    if (!el) return null;
    var node = el.parentElement;
    var depth = 0;
    var loose = null;
    var listFallback = null;
    while (node && node !== document.body && node !== document.documentElement && depth < 80) {
      depth++;
      if (countCandidatesIn(node, list, 2) >= 2) {
        if (isStrictScopeNode(node) ||
            (isOverlayLike(node) && (isScrollableY(node) || isScrollableX(node)))) {
          return { el: node, strict: true };
        }
        if (!loose) {
          var sw = swiperOf(node);
          if (sw) {
            if (carouselSlideOf(el)) {
              loose = { el: node, carousel: { el: node, kind: 'swiper', swiper: sw } };
            } else {
              // Swiper controls (prev/next arrows, pagination bullets) live in
              // the carousel container but must navigate spatially, not trap
              // horizontal focus in slide switching.
              loose = { el: node };
            }
          } else if (isHorizontalContainer(node, list)) {
            loose = { el: node, carousel: { el: node, kind: 'scroll' } };
          } else if (isScrollableY(node) || isScrollableX(node)) {
            loose = { el: node };
          }
        }
        if (isListLikeNode(node) && !loose) listFallback = { el: node };
      }
      node = node.parentElement;
    }
    if (loose) return { el: loose.el, strict: false, carousel: loose.carousel };
    if (listFallback) return { el: listFallback.el, strict: false };
    return null;
  }

  /** Finds an open popup menu controlled by/sibling to a trigger button. */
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
        if (countCandidatesIn(child, list, 2) >= 2) return { el: child, strict: true };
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

  // ---------------------------------------------------------------------------------------
  // Horizontal carousels (native scroll and transform-based widgets like Swiper)
  // ---------------------------------------------------------------------------------------

  function swiperOf(el) {
    if (!el) return null;
    try {
      var sw = el.swiper;
      if (sw && typeof sw.slidePrev === 'function' && typeof sw.slideNext === 'function') {
        // We manage carousel movement and focus ourselves; Swiper's automatic
        // scrollOnFocus fights that (and misbehaves with loop:true carousels).
        try {
          if (sw.params && sw.params.a11y) sw.params.a11y.scrollOnFocus = false;
        } catch (e1) {}
        return sw;
      }
    } catch (e) {}
    return null;
  }

  function swiperRealTotal(sw) {
    try {
      var slides = sw.slides || [];
      var seen = {};
      var n = 0;
      for (var i = 0; i < slides.length; i++) {
        var di = slides[i].getAttribute ? slides[i].getAttribute('data-swiper-slide-index') : null;
        var id = (di !== null && di !== '') ? ('d' + di) : ('i' + i);
        if (!seen[id]) { seen[id] = 1; n++; }
      }
      return n || slides.length || 0;
    } catch (e) { return 0; }
  }

  function swiperSlideTo(sw, index) {
    var loop = false;
    try { loop = !!(sw.params && sw.params.loop); } catch (e) {}
    try {
      if (loop && typeof sw.slideToLoop === 'function') {
        sw.slideToLoop(index, 0);
        return true;
      }
      if (typeof sw.slideTo === 'function') {
        sw.slideTo(index, 0);
        return true;
      }
    } catch (e2) {}
    return false;
  }

  function isHorizontalContainer(el, list) {
    if (!el) return false;
    try {
      var cs = styleOf(el);
      if (!cs) return false;
      if (!/(auto|scroll|overlay|hidden|clip)/.test(cs.overflowX || '')) return false;
      if (!(el.scrollWidth > el.clientWidth + 4)) return false;
    } catch (e) { return false; }
    return countCandidatesIn(el, list, 2) >= 2;
  }

  function findCarousel(el, list) {
    var node = el;
    var depth = 0;
    while (node && node !== document.body && node !== document.documentElement && depth < 40) {
      depth++;
      var sw = swiperOf(node);
      if (sw && countCandidatesIn(node, list, 2) >= 2) {
        return { el: node, kind: 'swiper', swiper: sw };
      }
      if (isHorizontalContainer(node, list)) return { el: node, kind: 'scroll' };
      node = node.parentElement;
    }
    return null;
  }

  function carouselButtonFor(car, dir) {
    if (!car || !car.el) return null;
    var rx = dir < 0
      ? /\b(prev|previous|back|left|zurueck|zurück)\b/i
      : /\b(next|forward|right|weiter)\b/i;
    var containers = [car.el, car.el.parentElement,
      car.el.parentElement && car.el.parentElement.parentElement];
    for (var ci = 0; ci < containers.length; ci++) {
      var root = containers[ci];
      if (!root) continue;
      var nodes;
      try { nodes = root.querySelectorAll('button,a,[role="button"],[tabindex]'); }
      catch (e) { continue; }
      for (var i = 0; i < nodes.length; i++) {
        var n = nodes[i];
        if (!n || !isElementAlive(n)) continue;
        if (n.disabled) continue;
        try { if (n.getAttribute('aria-disabled') === 'true') continue; } catch (e2) {}
        var sig = String(n.className || '') + ' ' + (n.id || '') + ' ' +
          ((n.getAttribute && n.getAttribute('aria-label')) || '') + ' ' +
          ((n.getAttribute && n.getAttribute('title')) || '') + ' ' +
          ((n.getAttribute && n.getAttribute('data-direction')) || '') + ' ' +
          ((n.getAttribute && n.getAttribute('rel')) || '');
        if (!rx.test(sig)) continue;
        var rr = rectOf(n);
        if (!rr || rr.width < 4 || rr.height < 4) continue;
        var vw = window.innerWidth || 0;
        var vh = window.innerHeight || 0;
        if (rr.right <= 0 || rr.left >= vw || rr.bottom <= 0 || rr.top >= vh) continue;
        return n;
      }
    }
    return null;
  }

  function clickCarouselButton(car, dir) {
    var btn = carouselButtonFor(car, dir);
    if (!btn) return false;
    try { btn.click(); return true; } catch (e) { return false; }
  }

  /**
   * Moves a carousel one step in [dir]. Returns true when the carousel moved.
   * Swiper uses speed 0 so focus and geometry update synchronously.
   */
  function moveCarousel(car, dir, currentEl, list) {
    if (!car) return false;
    var backward = dir === 'left';
    if (car.kind === 'swiper') {
      var sw = car.swiper;
      var group = 1;
      try {
        if (typeof sw.params.slidesPerGroup === 'number' && sw.params.slidesPerGroup > 0) {
          group = sw.params.slidesPerGroup;
        }
      } catch (e) {}
      var loop = false;
      try { loop = !!(sw.params && sw.params.loop); } catch (e) {}
      var total = swiperRealTotal(sw);
      var target = -1;
      var currentIdx = sw.activeIndex || 0;
      if (loop) {
        var real = (typeof sw.realIndex === 'number' && sw.realIndex >= 0) ? sw.realIndex : currentIdx;
        var lastStart = total > 0 ? Math.floor((total - 1) / group) * group : 0;
        // Stop at the real first/last group even for loop:true carousels; looping
        // backwards from the first card leaves focus on an off-screen clone.
        if (backward && real <= 0) return false;
        if (!backward && total > 0 && real >= lastStart) return false;
        target = backward ? real - group : real + group;
        if (target < 0) target = 0;
        if (total > 0 && target > lastStart) target = lastStart;
        if (target === real) return false;
      } else {
        var maxT = 0;
        try { maxT = sw.maxTranslate(); } catch (e) {}
        var tr = (typeof sw.translate === 'number') ? sw.translate : 0;
        if (backward ? tr >= -1 : tr <= maxT + 1.5) return false;
        target = currentIdx + (backward ? -group : group);
        if (target < 0) target = 0;
        if (total > 0 && target > total - 1) target = total - 1;
        if (target === currentIdx) return false;
      }
      // Swiper applies a speed-0 slide on the next frame, so activeIndex may
      // still hold the old value when slideToLoop returns. The move counts as
      // soon as it has been initiated; callers reselect after the update.
      if (!swiperSlideTo(sw, target)) {
        try {
          if (backward) sw.slidePrev(0);
          else sw.slideNext(0);
        } catch (e2) { return false; }
      }
      return true;
    }

    var sc = car.el;
    var max = sc.scrollWidth - sc.clientWidth;
    if (max <= 2) return false;
    var beforeLeft = sc.scrollLeft;
    if (backward ? beforeLeft <= 1 : beforeLeft >= max - 1) {
      return clickCarouselButton(car, dir);
    }
    var curR = currentEl ? rectOf(currentEl) : null;
    var step = curR ? Math.max(80, curR.width * 1.15)
      : Math.max(120, Math.round(sc.clientWidth * 0.6));
    step = Math.min(step, Math.max(120, Math.round(sc.clientWidth * 0.85)));
    var target = beforeLeft + (backward ? -step : step);
    target = Math.max(0, Math.min(max, target));
    if (backward && target > beforeLeft - 1) target = 0;
    if (!backward && target < beforeLeft + 1) target = max;
    try { sc.scrollBy({ left: target - beforeLeft, top: 0, behavior: 'instant' }); }
    catch (e) { try { sc.scrollLeft = target; } catch (e2) {} }
    if (Math.abs(sc.scrollLeft - beforeLeft) > 1) return true;
    if (clickCarouselButton(car, dir)) return true;
    try { sc.scrollLeft = target; } catch (e3) {}
    return Math.abs(sc.scrollLeft - beforeLeft) > 1;
  }

  // ---------------------------------------------------------------------------------------
  // Moving inside a scope
  // ---------------------------------------------------------------------------------------

  function filterCandidatesForMove(arr, dir, curInHeader, atTop, headerOf) {
    if (dir !== 'up' || curInHeader || atTop) return arr;
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      if (!headerOf(arr[i].el)) out.push(arr[i]);
    }
    return out;
  }

  function verticalScrollTargetIn(scopeEl, el) {
    if (!scopeEl) return null;
    var p = el;
    var depth = 0;
    while (p && depth < 80) {
      if (isScrollableY(p)) return p;
      if (p === scopeEl) break;
      p = p.parentElement;
      depth++;
    }
    return null;
  }

  function selectAfterCarouselMove(scope, dir, curInHeader, atTop, headerOf, focusEl) {
    if (!current || current !== focusEl) return false;
    var updated = candidates();
    var curR = rectOf(current);
    if (!curR) return false;
    var scoped = filterCandidatesForMove(
      candidatesIn(scope.el, updated), dir, curInHeader, atTop, headerOf);
    if (dir === 'left' || dir === 'right') scoped = filterCarouselCandidates(scoped, focusEl);
    var next = pickInDirection(curR, scoped, dir);
    if (next) { select(next.el); return true; }
    return false;
  }

  function carouselSlideOf(el) {
    try { return (el && el.closest) ? el.closest('.swiper-slide') : null; } catch (e) {}
    return null;
  }

  function carouselHrefOf(el) {
    try { return (el && el.getAttribute) ? (el.getAttribute('href') || '') : ''; } catch (e) {}
    return '';
  }

  function filterCarouselCandidates(list, currentEl) {
    var out = [];
    var areas = [];
    var vw = window.innerWidth || 0;
    var curSlide = currentEl ? carouselSlideOf(currentEl) : null;
    var curHref = currentEl ? carouselHrefOf(currentEl) : '';
    for (var i = 0; i < list.length; i++) {
      var c = list[i];
      var r = c.r || rectOf(c.el);
      if (!r) continue;
      var slide = carouselSlideOf(c.el);
      var sr = slide ? (rectOf(slide) || r) : r;
      var x1 = sr.left, x2 = sr.right;
      // Only fully visible slides are focus targets, so partially clipped
      // cards (or their title links) never steal a press or show a cut ring.
      if (vw > 0 && (x1 < -2 || x2 > vw + 2)) continue;
      var ok = true;
      var p = c.el.parentElement;
      var depth = 0;
      while (p && p !== document.body && p !== document.documentElement && depth < 40) {
        depth++;
        try {
          var cs = styleOf(p);
          if (cs && /(hidden|clip|auto|scroll|overlay)/.test(cs.overflowX || '')) {
            var pr = rectOf(p);
            if (pr && (x1 < pr.left - 2 || x2 > pr.right + 2)) { ok = false; break; }
          }
        } catch (e) {}
        p = p.parentElement;
      }
      if (!ok) continue;
      // A card often contains a cover link and a title link to the same URL.
      // Treat them as one focus stop (the larger target) so one Right/Left
      // press moves to the next card instead of bouncing inside the card.
      var href = carouselHrefOf(c.el);
      var area = r.width * r.height;
      if (slide && href && slide === curSlide && href === curHref) continue;
      if (slide && href) {
        var dup = -1;
        for (var k = 0; k < out.length; k++) {
          if (areas[k].slide === slide && areas[k].href === href) { dup = k; break; }
        }
        if (dup >= 0) {
          if (area > areas[dup].area) { out[dup] = c; areas[dup].area = area; }
          continue;
        }
      }
      out.push(c);
      areas.push({ slide: slide, href: href, area: area });
    }
    return out;
  }

  function moveInScope(scope, dir, list, curRect, curInHeader, atTop, headerOf) {
    // A horizontal carousel is one row: Up/Down leaves it instead of hopping
    // between cards whose text boxes have slightly different vertical centers.
    if ((dir === 'up' || dir === 'down') && !scope.strict && scope.carousel) return false;
    var scoped = filterCandidatesForMove(
      candidatesIn(scope.el, list), dir, curInHeader, atTop, headerOf);
    if ((dir === 'left' || dir === 'right') && scope.carousel) {
      scoped = filterCarouselCandidates(scoped, current);
    }
    if ((dir === 'up' || dir === 'down') && !scope.strict) {
      scoped = excludeFloatingFixed(scoped);
    }
    scoped = excludeSameVerticalBand(scoped, dir, curRect);
    var best = pickInDirection(curRect, scoped, dir);
    if (best) { selectSpatialTarget(best, dir, scoped, current); return true; }

    if (dir === 'left' || dir === 'right') {
      var car = scope.carousel || findCarousel(current, list);
      if (!scope.carousel && isSwiperControl(current, car)) car = null;
      if (car && moveCarousel(car, dir, current, list)) {
        var focusEl = current;
        if (!selectAfterCarouselMove(scope, dir, curInHeader, atTop, headerOf, focusEl)) {
          var retryCarouselFocus = function () {
            if (MODE === 'direct') {
              selectAfterCarouselMove(scope, dir, curInHeader, atTop, headerOf, focusEl);
            }
          };
          if (typeof requestAnimationFrame === 'function') {
            requestAnimationFrame(function () {
              requestAnimationFrame(retryCarouselFocus);
            });
          }
          setTimeout(retryCarouselFocus, 160);
        }
        return true;
      }
      // At the first/last card of a carousel keep focus in the row instead
      // of jumping out to floating widgets or unrelated controls beside it.
      if (scope.carousel) return true;
    } else {
      var scrollTarget = verticalScrollTargetIn(scope.el, current);
      if (scrollTarget) {
        var dirInt = dir === 'down' ? 1 : -1;
        if (canScroll(scrollTarget, dirInt)) {
          var step = Math.max(48, Math.min(120,
            Math.round((scrollTarget.clientHeight || 320) * 0.22)));
          if (scrollElementBy(scrollTarget, dirInt, step)) {
            var updated = candidates();
            var curR = rectOf(current) || curRect;
            var nextList = filterCandidatesForMove(
              candidatesIn(scope.el, updated), dir, curInHeader, atTop, headerOf);
            nextList = excludeFloatingFixed(nextList);
            nextList = excludeSameVerticalBand(nextList, dir, curR);
            var next = pickInDirection(curR, nextList, dir);
            if (next) selectSpatialTarget(next, dir, nextList, current);
            return true;
          }
        }
      }
    }
    return !!scope.strict;
  }

  function firstCandidateInCarousel(car, list) {
    if (car.kind === 'swiper') {
      swiperSlideTo(car.swiper, 0);
    } else {
      try {
        car.el.scrollTo({ left: 0, top: car.el.scrollTop || 0, behavior: 'instant' });
      } catch (e2) {
        try { car.el.scrollLeft = 0; } catch (e3) {}
      }
    }
    var updated = candidates();
    var pool = [];
    for (var i = 0; i < updated.length; i++) {
      try { if (car.el.contains(updated[i].el)) pool.push(updated[i]); } catch (e4) {}
    }
    if (!pool.length) return null;
    pool = filterCarouselCandidates(pool, null);
    if (!pool.length) return null;
    if (car.kind === 'swiper') {
      var slidePool = [];
      for (var si = 0; si < pool.length; si++) {
        if (carouselSlideOf(pool[si].el)) slidePool.push(pool[si]);
      }
      if (slidePool.length) pool = slidePool;
    }
    var best = pool[0];
    for (var j = 1; j < pool.length; j++) {
      var c = pool[j];
      if (c.r.left < best.r.left - 2 ||
          (Math.abs(c.r.left - best.r.left) <= 2 && c.r.top < best.r.top)) {
        best = c;
      }
    }
    return best;
  }

  function commonAncestor(a, b) {
    if (!a || !b) return null;
    var chain = [];
    var p = a;
    while (p) { chain.push(p); p = p.parentElement; }
    p = b;
    while (p) {
      if (chain.indexOf(p) >= 0) return p;
      p = p.parentElement;
    }
    return null;
  }

  // Two elements belong together when they live inside the same compact
  // component (card with cover + title, form row, ...), as opposed to two
  // independent cells of a page-level layout.
  function shareCompactGroup(a, b, list) {
    var lca = commonAncestor(a, b);
    if (!lca || lca === document.body || lca === document.documentElement) return false;
    try {
      var tag = (lca.tagName || '').toUpperCase();
      if (tag === 'MAIN' || tag === 'HTML' || tag === 'BODY') return false;
      var r = rectOf(lca);
      var vw = window.innerWidth || 1;
      var vh = window.innerHeight || 1;
      if (!r || r.width <= 0 || r.height <= 0) return false;
      var n = 0;
      for (var i = 0; i < list.length; i++) {
        try { if (lca.contains(list[i].el)) n++; } catch (e) {}
        if (n > 8) return false;
      }
      if (r.width > vw * 0.85 && r.height > 120) return false;
      if (r.height < vh * 0.65) return true;
    } catch (e2) {}
    return false;
  }

  // Enters a new row from the left, unless the target below/above belongs to
  // the same compact group as the current element.
  function chooseRowTarget(best, dir, list, currentEl) {
    if (dir !== 'up' && dir !== 'down') return best;
    var curR = currentEl ? rectOf(currentEl) : null;
    if (!curR) return best;
    var cy = (curR.top + curR.bottom) / 2;
    // Pick the nearest row in the pressed direction first, independent of the
    // current x position, then normalize the entry to that row's left edge.
    var seed = null;
    var seedDist = Infinity;
    for (var s = 0; s < list.length; s++) {
      var sc = list[s];
      if (!sc || sc.el === currentEl) continue;
      var sy = (sc.r.top + sc.r.bottom) / 2;
      var dist = dir === 'down' ? (sy - cy) : (cy - sy);
      if (dist <= 3) continue;
      if (dist < seedDist) { seedDist = dist; seed = sc; }
    }
    if (!seed) return best;
    var seedCy = (seed.r.top + seed.r.bottom) / 2;
    var bh = Math.max(1, seed.r.bottom - seed.r.top);
    var band = [];
    for (var i = 0; i < list.length; i++) {
      var c = list[i];
      if (!c || c.el === currentEl) continue;
      var r = c.r;
      var y = (r.top + r.bottom) / 2;
      if (dir === 'down' ? !(y > cy + 3) : !(y < cy - 3)) continue;
      var h = Math.max(1, r.bottom - r.top);
      var overlap = overlapLen(seed.r.top, seed.r.bottom, r.top, r.bottom);
      var sameRow = overlap > 0.25 * Math.min(bh, h) || Math.abs(y - seedCy) <= 12;
      if (sameRow) band.push(c);
    }
    if (!band.length) return best;
    for (var g = 0; g < band.length; g++) {
      if (shareCompactGroup(currentEl, band[g].el, list)) {
        if (!shareCompactGroup(currentEl, best.el, list)) return band[g];
        return best;
      }
    }
    var left = band[0];
    for (var j = 1; j < band.length; j++) {
      var cj = band[j];
      if (cj.r.left < left.r.left - 2 ||
          (Math.abs(cj.r.left - left.r.left) <= 2 && cj.r.top < left.r.top)) {
        left = cj;
      }
    }
    return left;
  }

  function selectSpatialTarget(best, dir, list, currentEl) {
    if (!best) return false;
    if (dir === 'up' || dir === 'down') {
      best = chooseRowTarget(best, dir, list, currentEl) || best;
      var currentCar = currentEl ? findCarousel(currentEl, list) : null;
      var targetCar = findCarousel(best.el, list);
      if (targetCar && isSwiperControl(best.el, targetCar)) targetCar = null;
      if (targetCar && isFadeSwiper(targetCar)) targetCar = null;
      if (targetCar && (!currentCar || currentCar.el !== targetCar.el)) {
        var front = firstCandidateInCarousel(targetCar, list);
        if (front) { select(front.el); return true; }
      }
    }
    select(best.el);
    return true;
  }

  function reselectAfterScroll(dir, container) {
    var all = candidates();
    var d = dir > 0 ? 'down' : 'up';
    var currentCar = current ? findCarousel(current, all) : null;
    var list = [];
    for (var i = 0; i < all.length; i++) {
      if (isFloatingFixed(all[i].el)) continue;
      if (currentCar && currentCar.el.contains(all[i].el)) continue;
      if (container) {
        try { if (!container.contains(all[i].el)) continue; } catch (e) { continue; }
      }
      list.push(all[i]);
    }
    if (!list.length) return false;
    var curR = current ? rectOf(current) : null;
    if (curR) {
      list = excludeSameVerticalBand(list, d, curR);
      var best = pickInDirection(curR, list, d);
      if (best) return selectSpatialTarget(best, d, list, current);
    }
    return false;
  }

  function scrollPage(dir, reselect) {
    if (MODE !== 'direct') return false;
    var h = window.innerHeight || 600;
    var delta = dir * Math.round(h * 0.62);
    var scrolled = false;
    var list = candidates();
    var scope = current ? findScope(current, list) : null;
    var anc = current ? scrollableAncestor(current) : null;
    if (!anc && scope && isScrollableY(scope.el)) anc = scope.el;
    if (scope && scope.strict && anc && !scope.el.contains(anc) && anc !== scope.el) anc = null;
    if (anc) {
      var before = anc.scrollTop;
      try { anc.scrollBy({ top: delta, behavior: 'instant' }); }
      catch (e) { try { anc.scrollTop = before + delta; } catch (e2) {} }
      scrolled = Math.abs(anc.scrollTop - before) > 2;
    }
    if (!scrolled && (!scope || !scope.strict)) scrolled = doWindowScroll(delta);
    if (!scrolled) return false;
    if (reselectAfterScroll(dir, anc)) return true;
    if (anc) {
      if (selectNearestCenter(anc)) return true;
      if (scope && scope.strict) return true;
    }
    if (!selectNearestCenter()) clearFocus();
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
  // Public movement API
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
      if (afterRemoval) { select(afterRemoval.el); return true; }
      if (!anchor) {
        var rep = pickReplacement(list);
        if (rep) { select(rep.el); return true; }
      }
      if (!selectFirst()) {
        if (dir === 'down' || dir === 'up') scrollPage(dir === 'down' ? 1 : -1, false);
      }
      return true;
    }

    var headerOf = makeHeaderLookup();
    var curInHeader = headerOf(current);
    var atTop = isAtNavigationTop();
    var scope = findScope(current, list);
    if (!scope) scope = openPopupScope(current, list);

    // 1) Open modal/menu/dialog: stay inside.
    if (scope && scope.strict) {
      moveInScope(scope, dir, list, curRect, curInHeader, atTop, headerOf);
      return true;
    }

    // Floating fixed widgets (chat bubble, ...) are not part of the page flow;
    // vertical movement from them scrolls the page like from any content edge.
    if ((dir === 'up' || dir === 'down') && isFloatingFixed(current)) {
      scrollPage(dir === 'down' ? 1 : -1, true);
      return true;
    }

    // 2) Down out of a top header goes to content, not to another header item.
    if (dir === 'down' && curInHeader) {
      var content = [];
      for (var hi = 0; hi < list.length; hi++) {
        var hc = list[hi];
        if (hc.el === current) continue;
        // Skip header items in the same vertical band (side-by-side nav),
        // but keep vertically separate header overlays such as open dropdown
        // menus reachable with Down.
        if (headerOf(hc.el) && hc.r &&
            overlapLen(curRect.top, curRect.bottom, hc.r.top, hc.r.bottom) > 2) continue;
        if (isBlockedPopupCandidate(hc.el) || hasFixedAncestor(hc.el)) continue;
        content.push(hc);
      }
      var headerTarget = pickInDirection(curRect, content, dir);
      if (headerTarget) { selectSpatialTarget(headerTarget, dir, content, current); return true; }
    }

    // 3) List/nav/carousel/scroll context: prefer inside, scroll, then leave.
    if (scope && moveInScope(scope, dir, list, curRect, curInHeader, atTop, headerOf)) return true;

    // 4) Free spatial navigation on the page.
    var currentCar = (dir === 'up' || dir === 'down') ? findCarousel(current, list) : null;
    if (isSwiperControl(current, currentCar)) currentCar = null;
    var others = [];
    for (var j = 0; j < list.length; j++) {
      if (list[j].el === current) continue;
      if (currentCar && currentCar.el.contains(list[j].el)) continue;
      others.push(list[j]);
    }
    others = filterCandidatesForMove(others, dir, curInHeader, atTop, headerOf);
    others = excludeFloatingFixed(others);
    if (dir === 'up' || dir === 'down') {
      others = excludeSameVerticalBand(others, dir, curRect);
    }
    var best = pickInDirection(curRect, others, dir);
    if (best) { selectSpatialTarget(best, dir, others, current); return true; }

    // 5) Vertical page scroll fallback.
    if (dir === 'down' || dir === 'up') scrollPage(dir === 'down' ? 1 : -1, true);
    return true;
  }

  function moveTab(step) {
    if (MODE !== 'direct') return false;
    if (fsEl) return true;
    installStyle();
    ensureMenu();
    var list = candidates();
    if (!list.length) return false;
    var pool = list;
    var scope = current ? findScope(current, list) : null;
    if (!scope || !scope.strict) {
      var pop = openPopupScope(current, list);
      if (pop) scope = pop;
    }
    if (scope && scope.strict) {
      var trapped = [];
      for (var t = 0; t < list.length; t++) {
        try {
          if (scope.el.contains(list[t].el)) trapped.push(list[t]);
        } catch (e) {}
      }
      if (trapped.length) pool = trapped;
    }
    var ordered = readingOrder(pool);
    if (!ordered.length) return false;
    var idx = -1;
    if (current) {
      for (var i = 0; i < ordered.length; i++) {
        if (ordered[i].el === current) { idx = i; break; }
      }
    }
    var nextIndex;
    if (idx < 0) nextIndex = step > 0 ? 0 : ordered.length - 1;
    else nextIndex = (idx + (step > 0 ? 1 : -1) + ordered.length) % ordered.length;
    select(ordered[nextIndex].el);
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
    // Large iframes/videos (embedded players) are handed to the built-in native
    // player by the app instead of entering the old browser page fullscreen.
    var playerTarget = false;
    if (!fsEl && el && (el.tagName === 'IFRAME' || el.tagName === 'VIDEO')) {
      var fr = rectOf(el);
      var vw0 = window.innerWidth || 1;
      var vh0 = window.innerHeight || 1;
      if (fr) {
        var visArea = Math.max(0, Math.min(fr.right, vw0) - Math.max(fr.left, 0)) *
                      Math.max(0, Math.min(fr.bottom, vh0) - Math.max(fr.top, 0));
        if (visArea >= vw0 * vh0 * 0.15) playerTarget = true;
      }
    }
    var prefix = playerTarget ? 'player:' : '';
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
    moveTab: moveTab,
    activate: activate,
    scrollPage: function (dir) { return scrollPage(dir > 0 ? 1 : -1, false); },
    scrollAtPoint: scrollAtPoint,
    setMode: setMode,
    toggleFullscreen: toggleFullscreen,
    exitFullscreen: exitFullscreen,
    isFullscreen: function () { return !!fsEl; },
    getFullscreenElement: function () { return fsEl; },
    getCurrentElement: function () { return current; },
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
  try {
    window.addEventListener('scroll', function () { updateFocusBox(); }, true);
    window.addEventListener('resize', function () { updateFocusBox(); });
  } catch (e) {}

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

    val JS = JS_PART1 + JS_PART2
}
