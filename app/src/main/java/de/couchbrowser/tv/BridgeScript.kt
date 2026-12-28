package de.couchbrowser.tv

/**
 * Generic bridge script that runs in every frame via document-start script
 * (including in cross-origin iframes of embedded players).
 *
 * - Reports focus state within the frame to the app via console markers:
 *   0 = no control, 1 = control in the bottom bar,
 *   2 = open menu/dropdown, 3 = other control, 4 = timeline slider.
 * - Executes generic app commands (focus step like Tab, menu keys,
 *   activate, seek, play/pause) and forwards them to the focused or
 *   nested frames.
 * - Draws a visible focus outline around the active element during
 *   keyboard navigation, even if the player itself has no custom focus style.
 */
internal object BridgeScript {
    const val FOCUS_MARKER = "__couchNavFocus:"
    const val NO_FOCUS_MARKER = "__couchNavNoFocus"

    const val JS = """
(function () {
  if (window.__couchNavBridge) return;
  window.__couchNavBridge = true;
  var FOCUS_MARKER = '$FOCUS_MARKER';
  var NO_FOCUS_MARKER = '$NO_FOCUS_MARKER';
  var RING_CLASS = '__couchFocus';
  var ringEl = null;
  var queryPausedVideo = null;
  var queryPausedWasPlaying = false;

  try {
    var st = document.createElement('style');
    st.textContent = '.__couchFocus{outline:3px solid #4d90fe !important;outline-offset:2px !important;}' +
      '.__couchIdleHidden{opacity:0 !important;visibility:hidden !important;pointer-events:none !important;}';
    (document.head || document.documentElement).appendChild(st);
  } catch (e) {}

  function logFocus(state) {
    try { console.log(FOCUS_MARKER + state); } catch (e) {}
  }

  function reportNoFocus() {
    try {
      if (window.top === window) console.log(NO_FOCUS_MARKER);
      else window.top.postMessage({ __couchNavNoFocus: 1 }, '*');
    } catch (e) {}
  }

  var managedFocus = (typeof WeakSet === 'function') ? new WeakSet() : null;
  function markManaged(el) {
    if (!el) return;
    try {
      if (managedFocus) managedFocus.add(el);
      else el.__couchManagedFocus = true;
    } catch (e) {}
  }
  function unmarkManaged(el) {
    if (!el) return;
    try {
      if (managedFocus) managedFocus.delete(el);
      else el.__couchManagedFocus = false;
    } catch (e) {}
  }
  function isManaged(el) {
    if (!el) return false;
    try {
      if (managedFocus) return managedFocus.has(el);
      return !!el.__couchManagedFocus;
    } catch (e) { return false; }
  }

  function clearRing() {
    if (!ringEl) return;
    try { ringEl.classList.remove(RING_CLASS); } catch (e) {}
    ringEl = null;
  }

  function setRing(el) {
    clearRing();
    if (!el || !el.classList) return;
    try { el.classList.add(RING_CLASS); ringEl = el; markManaged(el); } catch (e) {}
  }

  try { window.addEventListener('pointerdown', clearRing, true); } catch (e) {}
  try { window.addEventListener('touchstart', clearRing, true); } catch (e) {}
  try { window.addEventListener('blur', clearRing); } catch (e) {}

  function childFrames() {
    var out = [];
    try {
      var fs = document.querySelectorAll('iframe, frame');
      for (var i = 0; i < fs.length; i++) out.push(fs[i]);
    } catch (e) {}
    return out;
  }

  function broadcast(msg) {
    var frames = childFrames();
    for (var i = 0; i < frames.length; i++) {
      try { frames[i].contentWindow.postMessage(msg, '*'); } catch (e) {}
    }
  }

  function routeToFocusedChild(msg) {
    try {
      var a = document.activeElement;
      if (a && (a.tagName === 'IFRAME' || a.tagName === 'FRAME') && a.contentWindow) {
        a.contentWindow.postMessage(msg, '*');
        return true;
      }
    } catch (e) {}
    return false;
  }

  function routeToFullscreenChild(msg) {
    try {
      var a = document.activeElement;
      // Only when nothing in this document itself is focused, forward to the
      // page-fullscreen iframe (e.g. after a mode switch).
      if (a && a !== document.body && a !== document.documentElement) return false;
      var byId = document.querySelector('[data-tv-fullscreen="1"]');
      var fs = byId;
      if (!fs) {
        try {
          var nav = window.__tvNav;
          if (nav && nav.getFullscreenElement) fs = nav.getFullscreenElement();
        } catch (e2) {}
      }
      if (fs && (fs.tagName === 'IFRAME' || fs.tagName === 'FRAME') && fs.contentWindow) {
        fs.contentWindow.postMessage(msg, '*');
        return true;
      }
    } catch (e) {}
    return false;
  }

  function routeToChild(msg) {
    return routeToFocusedChild(msg) || routeToFullscreenChild(msg);
  }

  function isVisible(el) {
    try {
      if (!el) return false;
      var r = el.getBoundingClientRect();
      if (!r || r.width <= 0 || r.height <= 0) return false;
      var cs = getComputedStyle(el);
      if (cs.visibility === 'hidden' || cs.display === 'none' || Number(cs.opacity) === 0) return false;
      return true;
    } catch (e) { return false; }
  }

  function collectMediaDeep(videoOnly) {
    var out = [];
    var queue = [document];
    var roots = 0;
    var scanned = 0;
    while (queue.length && roots < 24) {
      var root = queue.shift();
      roots++;
      var sel = videoOnly ? 'video' : 'video,audio';
      try {
        var nodes = root.querySelectorAll(sel);
        for (var i = 0; i < nodes.length; i++) out.push(nodes[i]);
      } catch (eNodes) {}
      if (scanned >= 4000) continue;
      try {
        var all = root.querySelectorAll('*');
        for (var j = 0; j < all.length && scanned < 4000; j++) {
          scanned++;
          var el = all[j];
          if (el && el.shadowRoot) queue.push(el.shadowRoot);
        }
      } catch (eAll) {}
    }
    return out;
  }

  function bestVideo() {
    try {
      var vs = collectMediaDeep(true);
      var i, v, r;
      for (i = 0; i < vs.length; i++) {
        v = vs[i];
        try { if (!v.paused && !v.ended && v.readyState > 0) return v; } catch (e) {}
      }
      for (i = 0; i < vs.length; i++) {
        v = vs[i];
        try {
          r = v.getBoundingClientRect();
          if (r.width > 40 && r.height > 40) return v;
        } catch (e) {}
      }
      return vs.length ? vs[0] : null;
    } catch (e) { return null; }
  }

  function framePath() {
    var path = [];
    try {
      var w = window;
      while (w && w !== w.top && w.parent) {
        var p = w.parent;
        var idx = -1;
        try {
          for (var i = 0; i < p.frames.length; i++) {
            if (p.frames[i] === w) { idx = i; break; }
          }
        } catch (eIdx) {}
        path.unshift(idx);
        w = p;
      }
    } catch (ePath) {}
    return path;
  }

  function selectedFrameInfo() {
    var out = { path: [], urls: [] };
    try {
      var el = null;
      try {
        var fs = document.querySelector('[data-tv-fullscreen="1"]');
        if (fs && (fs.tagName === 'IFRAME' || fs.tagName === 'FRAME')) el = fs;
      } catch (eFs) {}
      if (!el) {
        var a = document.activeElement;
        if (a && (a.tagName === 'IFRAME' || a.tagName === 'FRAME')) el = a;
      }
      if (!el) {
        try {
          var nav = window.__tvNav;
          if (nav && nav.getCurrentElement) {
            var c = nav.getCurrentElement();
            if (c && (c.tagName === 'IFRAME' || c.tagName === 'FRAME')) el = c;
          }
        } catch (eNav) {}
      }
      if (!el) return out;
      var frames = document.querySelectorAll('iframe, frame');
      for (var i = 0; i < frames.length; i++) {
        if (frames[i] === el) { out.path = [i]; break; }
      }
      var src = '';
      try { src = el.currentSrc || el.src || el.getAttribute('src') || ''; } catch (eSrc) {}
      if (src) out.urls.push(String(src));
    } catch (eSel) {}
    return out;
  }

  function collectMediaCandidates(id) {
    var out = [];
    var frameUrl = '';
    try { frameUrl = String(location.href || ''); } catch (eUrl) {}
    var path = framePath();
    var vw = window.innerWidth || 1;
    var vh = window.innerHeight || 1;
    var viewportArea = vw * vh;
    var nodes = collectMediaDeep(false);
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var url = '';
      try { url = String(el.currentSrc || el.src || ''); } catch (eCur) {}
      if (!/^https?:/i.test(url)) {
        try {
          var ss = el.querySelectorAll('source');
          for (var j = 0; j < ss.length; j++) {
            var su = String(ss[j].src || ss[j].getAttribute('src') || '');
            if (/^https?:/i.test(su)) { url = su; break; }
          }
        } catch (eSrc) {}
      }
      if (!/^https?:/i.test(url)) continue;
      var rect = null;
      try { rect = el.getBoundingClientRect(); } catch (eRect) {}
      var duration = 0;
      var live = false;
      try {
        var rawDuration = Number(el.duration);
        if (isFinite(rawDuration) && rawDuration > 0) duration = rawDuration;
        else if (rawDuration === Infinity) live = true;
      } catch (eDur) {}
      var visible = isVisible(el);
      out.push({
        __couchMediaReply: id,
        url: url,
        frameUrl: frameUrl,
        framePath: path,
        tag: String(el.tagName || 'video').toLowerCase(),
        duration: duration,
        live: live,
        currentTime: Number(el.currentTime) || 0,
        paused: !!el.paused,
        ended: !!el.ended,
        readyState: Number(el.readyState) || 0,
        networkState: Number(el.networkState) || 0,
        hasError: !!(el.error) || (Number(el.networkState) === 3),
        visible: visible,
        area: rect ? Math.max(0, rect.width * rect.height) : 0,
        viewportArea: viewportArea,
        videoWidth: Number(el.videoWidth) || 0,
        videoHeight: Number(el.videoHeight) || 0
      });
    }
    function decodeConfigText(value) {
      var s = String(value || '');
      s = s.replace(/\\u0026/gi, '&').replace(/\\u003d/gi, '=').replace(/\\u003f/gi, '?');
      s = s.replace(/\\\//g, '/').replace(/&amp;/g, '&');
      return s;
    }
    function isManifestCandidateUrl(url) {
      if (!/^https?:\/\//i.test(url)) return false;
      var clean = String(url).split('#')[0].split('?')[0].toLowerCase();
      return /\.(m3u8|mpd|m3u)$/.test(clean);
    }
    function extractManifestUrlsFromText(raw) {
      var found = [];
      var localSeen = {};
      function remember(u) {
        if (found.length >= 16) return;
        var s = String(u || '').trim();
        if (!s) return;
        s = s.replace(/[)}\]"'<>]+$/, '');
        if (!/^https?:\/\//i.test(s)) return;
        if (!isManifestCandidateUrl(s)) return;
        if (localSeen[s]) return;
        localSeen[s] = true;
        found.push(s);
      }
      var s = decodeConfigText(raw).slice(0, 200000);
      var re = /https?:\/\/[^\s"'<>\\]+/g;
      var m;
      while ((m = re.exec(s))) {
        var candidate = m[0].replace(/&amp;/g, '&').replace(/[),.;]+$/, '');
        if (isManifestCandidateUrl(candidate)) remember(candidate);
      }
      var keyRe = /["']?(hlsManifestUrl|hlsUrl|hls_url|dashManifestUrl|dashUrl|dash_url|manifestUrl|manifest_url|playlistUrl)["']?\s*[:=]\s*["']([^"']+)["']/gi;
      while ((m = keyRe.exec(s))) {
        if (found.length >= 16) break;
        var ku = decodeConfigText(m[2]);
        if (/^https?:\/\//i.test(ku)) {
          if (localSeen[ku]) continue;
          localSeen[ku] = true;
          found.push(ku);
        }
      }
      return found;
    }
    var manifestUrls = [];
    var manifestSeen = {};
    function addManifest(u) {
      if (manifestUrls.length >= 16) return;
      var s = String(u || '').trim();
      if (!s || manifestSeen[s]) return;
      if (!/^https?:\/\//i.test(s)) return;
      manifestSeen[s] = true;
      manifestUrls.push(s);
    }
    try {
      var cfgNodes = document.querySelectorAll('[data-options],[data-config],[data-player-config],[data-player],[data-video-config],[data-video],[data-movie-options]');
      for (var ci = 0; ci < cfgNodes.length; ci++) {
        var attrs = cfgNodes[ci].attributes || [];
        for (var ai = 0; ai < attrs.length; ai++) {
          var av = String(attrs[ai].value || '');
          if (av.indexOf('http') < 0) continue;
          var found = extractManifestUrlsFromText(av);
          for (var fi = 0; fi < found.length; fi++) addManifest(found[fi]);
        }
      }
      var entries = performance.getEntriesByType ? performance.getEntriesByType('resource') : [];
      for (var pi = 0; pi < entries.length; pi++) {
        var pu = String(entries[pi].name || '');
        if (isManifestCandidateUrl(pu)) addManifest(pu);
      }
      if (!manifestUrls.length) {
        var scripts = document.querySelectorAll('script');
        var scannedChars = 0;
        for (var si = 0; si < scripts.length && scannedChars < 400000; si++) {
          if (scripts[si].src) continue;
          var st = String(scripts[si].textContent || '');
          if (!st || st.indexOf('http') < 0) continue;
          scannedChars += st.length;
          var sf = extractManifestUrlsFromText(st);
          for (var sfi = 0; sfi < sf.length; sfi++) addManifest(sf[sfi]);
        }
      }
    } catch (eManifest) {}
    for (var mi = 0; mi < manifestUrls.length; mi++) {
      out.push({
        __couchMediaReply: id,
        url: manifestUrls[mi],
        frameUrl: frameUrl,
        framePath: path,
        tag: 'manifest',
        duration: 0,
        live: false,
        currentTime: 0,
        paused: true,
        ended: false,
        readyState: 0,
        networkState: 0,
        hasError: false,
        visible: false,
        area: 0,
        viewportArea: viewportArea,
        videoWidth: 0,
        videoHeight: 0
      });
    }
    return out;
  }

  function toggleVideo(v) {
    try {
      if (!v) return false;
      if (v.paused || v.ended) {
        var p = v.play();
        if (p && p.catch) p.catch(function () {});
      } else {
        v.pause();
      }
      return true;
    } catch (e) { return false; }
  }

  function toggleBest() {
    return toggleVideo(bestVideo());
  }

  function seekLocal(delta) {
    try {
      var v = bestVideo();
      if (!v) return false;
      var cur = Number(v.currentTime) || 0;
      var dur = Number(v.duration);
      var target = cur + delta;
      if (isFinite(dur) && dur > 0) target = Math.min(Math.max(0, target), Math.max(0, dur - 0.25));
      else target = Math.max(0, target);
      v.currentTime = target;
      try { v.dispatchEvent(new Event('timeupdate')); } catch (e) {}
      return true;
    } catch (e) { return false; }
  }

  function isControlElement(e) {
    if (!e) return false;
    var tag = (e.tagName || '').toLowerCase();
    if (tag === 'a' || tag === 'button' || tag === 'input' || tag === 'select' ||
        tag === 'textarea' || tag === 'summary' || tag === 'video' || tag === 'audio') return true;
    var role = '';
    try { role = (e.getAttribute('role') || '').toLowerCase(); } catch (x) {}
    return role === 'button' || role === 'link' || role === 'slider' ||
      role === 'menuitem' || role === 'menuitemradio' || role === 'menuitemcheckbox' ||
      role === 'option' || role === 'tab' || role === 'checkbox' || role === 'radio' ||
      role === 'switch' || role === 'textbox' || role === 'combobox' || role === 'spinbutton';
  }

  function focusableList() {
    var out = [];
    var sel = 'a[href],button,input,select,textarea,video[controls],audio[controls],summary,[tabindex],[contenteditable=""],[contenteditable="true"],[role="button"],[role="slider"],[role="menuitem"],[role="menuitemradio"],[role="menuitemcheckbox"],[role="option"],[role="tab"]';
    var all;
    try { all = document.querySelectorAll(sel); } catch (e) { return out; }
    var vw = window.innerWidth || 1, vh = window.innerHeight || 1;
    for (var i = 0; i < all.length; i++) {
      var e = all[i];
      if (out.indexOf(e) >= 0) continue;
      try { if (e.disabled || e.getAttribute('aria-disabled') === 'true') continue; } catch (x) {}
      var ti = null;
      try { ti = e.getAttribute('tabindex'); } catch (x) {}
      if (ti !== null && Number(ti) < 0) {
        // Custom player controls/overlays often use role="button" with
        // tabindex="-1" (e.g. "Click to Unmute"); keep those reachable via
        // D-pad focus navigation, but skip natively focusable elements
        // explicitly removed from tab order.
        var roleNeg = '';
        try { roleNeg = (e.getAttribute('role') || '').toLowerCase(); } catch (x2) {}
        var customInteractive = roleNeg === 'button' || roleNeg === 'link' ||
          roleNeg === 'slider' || roleNeg === 'menuitem' || roleNeg === 'menuitemradio' ||
          roleNeg === 'menuitemcheckbox' || roleNeg === 'option' || roleNeg === 'tab' ||
          roleNeg === 'checkbox' || roleNeg === 'radio' || roleNeg === 'switch';
        if (!customInteractive) continue;
      }
      var tag = (e.tagName || '').toLowerCase();
      if (tag === 'input' && e.type === 'hidden') continue;
      // Skip large containers/overlays (e.g. the player frame or a full-screen
      // click layer) even if they carry an interactive role.
      try {
        var rr = e.getBoundingClientRect();
        if ((rr.width * rr.height) >= (vw * vh * 0.4)) continue;
      } catch (x) {}
      if (!isVisible(e)) continue;
      out.push(e);
    }
    return out;
  }

  function keyboardTarget() {
    var a = document.activeElement;
    if (a && a !== document.body && a !== document.documentElement &&
        a.tagName !== 'IFRAME' && a.tagName !== 'FRAME') return a;
    var v = bestVideo();
    if (v) return v;
    return document.body || document.documentElement;
  }

  function dispatchSyntheticKey(target, type, key, code, keyCode) {
    try {
      var ev = new KeyboardEvent(type, {
        key: key, code: code, keyCode: keyCode, which: keyCode, bubbles: true, cancelable: true
      });
      target.dispatchEvent(ev);
    } catch (e) {}
  }

  // Triggers the same activity as a native Tab key press:
  // players show their control bar and enable their keyboard focus style.
  function emulateTabActivity() {
    var t = keyboardTarget();
    if (!t) return;
    dispatchSyntheticKey(t, 'keydown', 'Tab', 'Tab', 9);
    dispatchSyntheticKey(t, 'keyup', 'Tab', 'Tab', 9);
  }

  function focusElement(target) {
    try { target.focus({ preventScroll: true }); } catch (e) { try { target.focus(); } catch (e2) {} }
    try { target.scrollIntoView({ block: 'nearest', inline: 'nearest' }); } catch (e) {}
    setRing(target);
  }

  var pendingFocusDir = 0;
  var pendingFocusTimer = 0;

  function cancelPendingFocus() {
    if (pendingFocusTimer) {
      clearTimeout(pendingFocusTimer);
      pendingFocusTimer = 0;
    }
    pendingFocusDir = 0;
  }

  function focusStep(dir) {
    if (pendingFocusTimer) {
      // While the control bar is still appearing, only remember the direction.
      pendingFocusDir = dir;
      return true;
    }
    if (focusStepOnce(dir)) return true;
    // After the Tab pulse, the control bar only becomes visible in the next frame
    // (CSS transition). So wait briefly and retry the step.
    pendingFocusDir = dir;
    var attempts = 0;
    function retry() {
      pendingFocusTimer = setTimeout(function () {
        pendingFocusTimer = 0;
        if (!pendingFocusDir) return;
        if (focusStepOnce(pendingFocusDir)) {
          pendingFocusDir = 0;
          return;
        }
        if (++attempts < 8) {
          retry();
        } else {
          pendingFocusDir = 0;
          reportNoFocus();
        }
      }, 45);
    }
    retry();
    return true;
  }

  function focusStepOnce(dir) {
    emulateTabActivity();
    var list = focusableList();
    if (!list.length) return false;
    var a = document.activeElement;
    var idx = -1;
    for (var i = 0; i < list.length; i++) if (list[i] === a) { idx = i; break; }
    var n = list.length;
    var next;
    if (idx < 0) next = dir > 0 ? 0 : n - 1;
    else next = (idx + (dir < 0 ? -1 : 1) + n) % n;
    focusElement(list[next]);
    return true;
  }

  function keyInfo(key) {
    switch (key) {
      case 'ArrowUp': case 'Up': return ['ArrowUp', 'ArrowUp', 38];
      case 'ArrowDown': case 'Down': return ['ArrowDown', 'ArrowDown', 40];
      case 'ArrowLeft': case 'Left': return ['ArrowLeft', 'ArrowLeft', 37];
      case 'ArrowRight': case 'Right': return ['ArrowRight', 'ArrowRight', 39];
      case 'Enter': return ['Enter', 'Enter', 13];
      case 'Escape': case 'Esc': return ['Escape', 'Escape', 27];
      case 'Tab': return ['Tab', 'Tab', 9];
      default: return null;
    }
  }

  // Sends a real key sequence (keydown+keyup) to the focused element so
  // menus run their own keyboard navigation including auto-scroll.
  function sendKey(key) {
    var info = keyInfo(key);
    if (!info) return false;
    var t = keyboardTarget();
    if (!t) return false;
    dispatchSyntheticKey(t, 'keydown', info[0], info[1], info[2]);
    dispatchSyntheticKey(t, 'keyup', info[0], info[1], info[2]);
    try {
      var n = document.activeElement;
      if (n && n !== document.body && n !== document.documentElement &&
          n.tagName !== 'IFRAME' && n.tagName !== 'FRAME' && isVisible(n)) setRing(n);
    } catch (e) {}
    return true;
  }

  function activateFocused() {
    var a = document.activeElement;
    if (!a || a === document.body || a === document.documentElement) return false;
    var tag = (a.tagName || '').toLowerCase();
    if (tag === 'iframe' || tag === 'frame') return false;
    if (tag === 'video' || tag === 'audio') return toggleVideo(a);
    var role = '';
    try { role = (a.getAttribute('role') || '').toLowerCase(); } catch (e) {}
    if (role === 'slider') return false;
    if (!isVisible(a)) return false;
    // Send a click with real coordinates at the element center: some players
    // ignore programmatic clicks without position (pageX/pageY == 0).
    try {
      var r = a.getBoundingClientRect();
      var x = r.left + r.width / 2;
      var y = r.top + r.height / 2;
      var ev = new MouseEvent('click', {
        bubbles: true, cancelable: true, view: window,
        clientX: x, clientY: y, screenX: x, screenY: y,
        button: 0, buttons: 0, detail: 1
      });
      a.dispatchEvent(ev);
      return true;
    } catch (e) {
      try { a.click(); return true; } catch (e2) { return false; }
    }
  }

  function resetFocus() {
    cancelPendingFocus();
    clearRing();
    try {
      var a = document.activeElement;
      // Close an open menu/dropdown before the focus reset so it does not stay
      // open without focus or keyboard control after a mode switch.
      if (a && a !== document.body && a !== document.documentElement && inMenuContext(a)) {
        var kt = keyboardTarget();
        dispatchSyntheticKey(kt, 'keydown', 'Escape', 'Escape', 27);
        dispatchSyntheticKey(kt, 'keyup', 'Escape', 'Escape', 27);
      }
    } catch (e) {}
    try {
      var a = document.activeElement;
      if (a && a.blur && a !== document.body && a !== document.documentElement) a.blur();
    } catch (e) {}
    reportNoFocus();
    broadcast({ __couchNavCmd: 'resetFocus' });
  }

  function handleCommand(msg) {
    noteActivity();
    var cmd = msg.__couchNavCmd;
    if (cmd === 'focusStep') {
      if (routeToChild(msg)) return;
      if (!focusStep(Number(msg.dir) || 1)) reportNoFocus();
      return;
    }
    if (cmd === 'key') {
      if (routeToChild(msg)) return;
      if (!sendKey(msg.key)) reportNoFocus();
      return;
    }
    if (cmd === 'activate') {
      if (routeToChild(msg)) return;
      if (!activateFocused()) {
        if (childFrames().length && !bestVideo()) broadcast(msg);
        else toggleBest();
      }
      return;
    }
    if (cmd === 'toggle') {
      if (routeToChild(msg)) return;
      if (toggleBest()) return;
      broadcast(msg);
      return;
    }
    if (cmd === 'seek') {
      if (routeToChild(msg)) return;
      if (seekLocal(Number(msg.delta) || 0)) return;
      broadcast(msg);
      return;
    }
    if (cmd === 'undoTimePause') {
      try {
        if (queryPausedVideo && queryPausedWasPlaying && queryPausedVideo.paused) {
          var up = queryPausedVideo.play();
          if (up && up.catch) up.catch(function () {});
        }
      } catch (eUndo) {}
      queryPausedVideo = null;
      queryPausedWasPlaying = false;
      broadcast(msg);
      return;
    }
    if (cmd === 'setTime') {
      var target = Number(msg.time);
      if (isFinite(target) && target >= 0) {
        try {
          var tv = bestVideo();
          if (tv) {
            var td = Number(tv.duration);
            if (isFinite(td) && td > 0) target = Math.min(target, Math.max(0, td - 0.25));
            tv.currentTime = target;
            try { tv.dispatchEvent(new Event('timeupdate')); } catch (eTv) {}
            if (msg.play === true) {
              try {
                var tp = tv.play();
                if (tp && tp.catch) tp.catch(function () {});
              } catch (ePlay) {}
            } else if (msg.play === false) {
              try { tv.pause(); } catch (ePause) {}
            }
          }
        } catch (eTime) {}
      }
      queryPausedVideo = null;
      queryPausedWasPlaying = false;
      broadcast(msg);
      return;
    }
    if (cmd === 'resetFocus') {
      // If focus in the top frame is on the fullscreen iframe, forward the reset
      // there so the iframe keeps its own focus.
      if (routeToChild(msg)) return;
      resetFocus();
      return;
    }
    broadcast(msg);
  }

  function inMenuContext(a) {
    try {
      if (a.closest && a.closest('[role="menu"],[role="listbox"],[role="dialog"],[role="menuitem"],[role="menuitemradio"],[role="menuitemcheckbox"],[role="option"],[role="tablist"],[role="tree"],[aria-haspopup="menu"]')) {
        return true;
      }
    } catch (e) {}
    try {
      var ctrl = a.getAttribute ? a.getAttribute('aria-controls') : null;
      if (ctrl) {
        var t = document.getElementById(ctrl);
        if (t && isVisible(t)) {
          if (t.getAttribute('role') === 'menu' || t.getAttribute('role') === 'listbox' ||
              t.querySelector('[role="menu"],[role="menuitem"],[role="menuitemradio"],[role="option"]')) {
            return true;
          }
        }
      }
    } catch (e) {}
    // Open overlay menu: a close ancestor (e.g. the menu bar) contains a
    // visible menu/listbox. When the menu is closed, this is not visible.
    try {
      var node = a.parentElement, depth = 0;
      while (node && node !== document.body && node !== document.documentElement && depth < 6) {
        var ms = node.querySelectorAll('[role="menu"],[role="listbox"]');
        for (var i = 0; i < ms.length; i++) {
          if (ms[i] === a) continue;
          if (isVisible(ms[i])) return true;
        }
        node = node.parentElement;
        depth++;
      }
    } catch (e) {}
    return false;
  }

  function classifyFocus() {
    try {
      var a = document.activeElement;
      if (!a || a === document.body || a === document.documentElement) return 0;
      var tag = (a.tagName || '').toLowerCase();
      // Focus is on a child frame: it reports its own focus.
      if (tag === 'iframe' || tag === 'frame') return -1;
      var r = a.getBoundingClientRect();
      if (!r || r.width <= 0 || r.height <= 0) return 0;
      var vw = window.innerWidth || 1;
      var vh = window.innerHeight || 1;
      // Large, non-interactive containers (e.g. the player frame) count as
      // "no control focused".
      if (!isControlElement(a) && (r.width * r.height) >= (vw * vh * 0.4)) return 0;
      if (inMenuContext(a)) return 2;
      var role = '';
      try { role = (a.getAttribute('role') || '').toLowerCase(); } catch (e) {}
      if (role === 'slider' || (tag === 'input' && (a.type || '').toLowerCase() === 'range')) return 4;
      if ((r.top + r.height / 2) >= vh * 0.72) return 1;
      return 3;
    } catch (e) { return 0; }
  }

  var reportTimer = 0;
  function reportFocus() {
    try {
      if (reportTimer) return;
      reportTimer = setTimeout(function () {
        reportTimer = 0;
        var state = classifyFocus();
        if (state < 0) return;
        if (state === 0) clearRing();
        if (window.top === window) logFocus(state);
        else window.top.postMessage({ __couchNavFocus: state }, '*');
      }, 20);
    } catch (e) {}
  }

  function onFocusIn(ev) {
    noteActivity();
    cancelPendingFocus();
    try {
      var t = ev && ev.target;
      if (t && t.classList && !t.classList.contains('__tv_focus_ring')) {
        var tag0 = (t.tagName || '').toLowerCase();
        if (tag0 !== 'iframe' && tag0 !== 'frame') markManaged(t);
      }
      if (ringEl && t && t !== ringEl && !(ringEl.contains && ringEl.contains(t))) {
        var tag = (t.tagName || '').toLowerCase();
        if (t.classList && tag !== 'iframe' && tag !== 'frame') setRing(t);
        else clearRing();
      }
    } catch (e) {}
    reportFocus();
  }

  try {
    document.addEventListener('focusin', onFocusIn, true);
    document.addEventListener('focusout', reportFocus, true);
  } catch (e) {}

  // Auto-hide player controls: while a video plays, a lingering focused control
  // keeps many players from hiding their control bar. After a short idle period
  // blur the focused control and clear the focus ring so controls can disappear.
  var lastActivityAt = Date.now();
  var IDLE_BLUR_MS = 2500;
  var idleHidden = [];
  function noteActivity() {
    lastActivityAt = Date.now();
    if (idleHidden.length) {
      for (var i = 0; i < idleHidden.length; i++) {
        try { idleHidden[i].classList.remove('__couchIdleHidden'); } catch (e) {}
      }
      idleHidden = [];
    }
  }
  try {
    window.addEventListener('pointerdown', noteActivity, true);
    window.addEventListener('mousemove', noteActivity, true);
    window.addEventListener('touchstart', noteActivity, true);
    window.addEventListener('keydown', noteActivity, true);
  } catch (e) {}

  function isTextEditable(el) {
    try {
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'textarea' || tag === 'select') return true;
      if (el.isContentEditable) return true;
      if (tag === 'input') {
        var type = String(el.type || 'text').toLowerCase();
        return type !== 'button' && type !== 'submit' && type !== 'reset' &&
               type !== 'checkbox' && type !== 'radio' && type !== 'range' &&
               type !== 'file' && type !== 'image' && type !== 'color';
      }
    } catch (e) {}
    return false;
  }

  function hasPlayingVideo() {
    try {
      var vs = collectMediaDeep(true);
      for (var i = 0; i < vs.length; i++) {
        if (vs[i] && !vs[i].paused && !vs[i].ended && vs[i].readyState > 0) return true;
      }
    } catch (e) {}
    return false;
  }

  var lastLeaveAt = 0;
  var descendantMediaPlaying = false;
  var descendantMediaAt = 0;
  var lastMediaReported = false;
  var lastMediaReportAt = 0;
  function dispatchIdleLeave() {
    var opts = { bubbles: false, cancelable: true, view: window, clientX: -1, clientY: -1 };
    try { window.dispatchEvent(new MouseEvent('mouseleave', opts)); } catch (e) {}
    try { document.dispatchEvent(new MouseEvent('mouseleave', opts)); } catch (e) {}
    try { if (document.body) document.body.dispatchEvent(new MouseEvent('mouseleave', opts)); } catch (e) {}
    try {
      if (typeof PointerEvent === 'function') {
        window.dispatchEvent(new PointerEvent('pointerleave', opts));
        document.dispatchEvent(new PointerEvent('pointerleave', opts));
      }
    } catch (e) {}
    try {
      var vs = collectMediaDeep(true);
      for (var i = 0; i < vs.length; i++) {
        vs[i].dispatchEvent(new MouseEvent('mouseleave', opts));
      }
    } catch (e) {}
  }

  function hasLargePlayingVideo() {
    try {
      var vw = window.innerWidth || 1;
      var vh = window.innerHeight || 1;
      var vs = collectMediaDeep(true);
      for (var i = 0; i < vs.length; i++) {
        var v = vs[i];
        if (!v || v.paused || v.ended || v.readyState <= 0) continue;
        var r = v.getBoundingClientRect();
        if (!r || r.width <= 0 || r.height <= 0) continue;
        var w = Math.max(0, Math.min(r.right, vw) - Math.max(r.left, 0));
        var h = Math.max(0, Math.min(r.bottom, vh) - Math.max(r.top, 0));
        if ((w * h) >= (vw * vh * 0.3)) return true;
      }
    } catch (e) {}
    return false;
  }

  function reportMediaState() {
    try {
      if (window.top === window) return;
      var playing = hasLargePlayingVideo();
      var now = Date.now();
      if (playing === lastMediaReported && now - lastMediaReportAt < 2000) return;
      lastMediaReported = playing;
      lastMediaReportAt = now;
      window.top.postMessage({ __couchMediaPlaying: playing ? 1 : 0 }, '*');
    } catch (e) {}
  }

  // Hide small floating player widgets (e.g. "Copy Embed") that stay visible
  // while a video plays, until the next user interaction in the page.
  function hideIdleOverlays() {
    try {
      if (!document.body) return;
      var vw = window.innerWidth || 1;
      var vh = window.innerHeight || 1;
      var all = document.body.querySelectorAll('a,button,[role="button"],div,span');
      var limit = Math.min(all.length, 4000);
      var pattern = /copy\s*embed|copy\s*code|embed\s*(code|video|player)|copy\s*link/i;
      for (var i = 0; i < limit; i++) {
        var el = all[i];
        if (!el || !el.classList || el.classList.contains('__couchIdleHidden')) continue;
        var txt = '';
        try { txt = (el.textContent || '').replace(/\s+/g, ' ').trim(); } catch (e) { continue; }
        if (!txt || txt.length > 40 || !pattern.test(txt)) continue;
        var r;
        try { r = el.getBoundingClientRect(); } catch (e) { continue; }
        if (r.width < 8 || r.height < 8) continue;
        if ((r.width * r.height) > vw * vh * 0.12) continue;
        if (r.bottom <= 0 || r.top >= vh || r.right <= 0 || r.left >= vw) continue;
        var floating = false;
        var p = el;
        for (var d = 0; d < 5 && p && p !== document.body; d++) {
          try {
            var cs = getComputedStyle(p);
            if (cs && (cs.position === 'fixed' || cs.position === 'absolute' || cs.position === 'sticky')) {
              floating = true;
              break;
            }
          } catch (e2) {}
          p = p.parentElement;
        }
        if (!floating) continue;
        try {
          el.classList.add('__couchIdleHidden');
          idleHidden.push(el);
        } catch (e3) {}
      }
    } catch (e) {}
  }

  function idleTick() {
    try {
      reportMediaState();
      var now = Date.now();
      if (now - lastActivityAt < IDLE_BLUR_MS) return;
      var a = document.activeElement;
      var hasFocus = !!(a && a !== document.body && a !== document.documentElement);
      // Never blur elements navigated by NavScript (main-page focus / iframe ring),
      // but still allow idle overlay hiding while a large player is active.
      var navRingFocus = !!(hasFocus && a.classList && a.classList.contains('__tv_focus_ring'));
      if (hasFocus && !navRingFocus) {
        if (isTextEditable(a) || inMenuContext(a)) return;
        if (hasPlayingVideo() && isManaged(a)) {
          try { a.blur(); } catch (e) {}
          unmarkManaged(a);
          clearRing();
          reportNoFocus();
          a = document.activeElement;
          hasFocus = !!(a && a !== document.body && a !== document.documentElement);
        }
      }
      if (!hasFocus && ringEl) clearRing();
      if (hasFocus && !navRingFocus) return;
      var playing = hasLargePlayingVideo() ||
        (descendantMediaPlaying && now - descendantMediaAt < 5000);
      if (!playing) return;
      // Repeat periodically while idle so controls that are re-shown by the
      // player without user input (e.g. stream events) are hidden again too.
      if (now - lastLeaveAt < IDLE_BLUR_MS) return;
      lastLeaveAt = now;
      dispatchIdleLeave();
      hideIdleOverlays();
    } catch (e) {}
  }
  try { setInterval(idleTick, 500); } catch (e) {}

  function isDescendantFrameSource(src) {
    if (!src || src === window) return false;
    var stack = [window];
    var seen = 0;
    while (stack.length && seen < 128) {
      var w = stack.pop();
      seen++;
      var n = 0;
      try { n = w.frames.length; } catch (e) { n = 0; }
      for (var i = 0; i < n; i++) {
        var f = null;
        try { f = w.frames[i]; } catch (e) { continue; }
        if (!f) continue;
        if (f === src) return true;
        stack.push(f);
      }
    }
    return false;
  }

  window.addEventListener('message', function (ev) {
    var d = ev && ev.data;
    if (!d || typeof d !== 'object') return;
    var isTop = window.top === window;
    if (d.__couchMediaPlaying !== undefined) {
      if (isTop && isDescendantFrameSource(ev.source)) {
        descendantMediaPlaying = !!Number(d.__couchMediaPlaying);
        descendantMediaAt = Date.now();
      }
      return;
    }
    if (d.__couchNavFocus !== undefined) {
      if (isTop && isDescendantFrameSource(ev.source)) {
        var st = Number(d.__couchNavFocus);
        if (!isNaN(st)) logFocus(st);
      }
      return;
    }
    if (d.__couchNavNoFocus !== undefined) {
      if (isTop && isDescendantFrameSource(ev.source)) {
        try { console.log(NO_FOCUS_MARKER); } catch (e) {}
      }
      return;
    }
    if (d.__couchMediaReply) {
      var mediaReplyId = String(d.__couchMediaReply);
      if (isTop) {
        if (!isDescendantFrameSource(ev.source)) return;
        if (!window.__couchMediaReplies) window.__couchMediaReplies = {};
        if (!window.__couchMediaReplies[mediaReplyId]) window.__couchMediaReplies[mediaReplyId] = [];
        window.__couchMediaReplies[mediaReplyId].push(d);
      } else {
        if (!isDescendantFrameSource(ev.source)) return;
        try { window.parent.postMessage(d, '*'); } catch (eMediaFwd) {}
      }
      return;
    }
    if (d.__couchMediaQuery) {
      if (isTop) {
        if (ev.source !== window) return;
      } else {
        if (ev.source !== window.parent) return;
      }
      var mediaQueryId = String(d.__couchMediaQuery);
      if (isTop) {
        if (!window.__couchMediaReplies) window.__couchMediaReplies = {};
        if (!window.__couchMediaReplies[mediaQueryId]) window.__couchMediaReplies[mediaQueryId] = [];
        if (!window.__couchMediaSelected) window.__couchMediaSelected = {};
        window.__couchMediaSelected[mediaQueryId] = selectedFrameInfo();
      }
      var ownMedia = collectMediaCandidates(mediaQueryId);
      if (isTop) {
        for (var moi = 0; moi < ownMedia.length; moi++) {
          window.__couchMediaReplies[mediaQueryId].push(ownMedia[moi]);
        }
      } else {
        for (var mpi = 0; mpi < ownMedia.length; mpi++) {
          try { window.parent.postMessage(ownMedia[mpi], '*'); } catch (eOwnMedia) {}
        }
      }
      var mediaFrames = childFrames();
      for (var mfi = 0; mfi < mediaFrames.length; mfi++) {
        try {
          mediaFrames[mfi].contentWindow.postMessage({ __couchMediaQuery: mediaQueryId }, '*');
        } catch (eMediaChild) {}
      }
      return;
    }
    if (d.__couchTimeReply) {
      var replyId = String(d.__couchTimeReply);
      if (isTop) {
        if (!isDescendantFrameSource(ev.source)) return;
        if (window.__couchStreamTimes && window.__couchStreamTimes[replyId]) {
          window.__couchStreamTimes[replyId].push(d);
        }
      } else {
        if (!isDescendantFrameSource(ev.source)) return;
        try { window.parent.postMessage(d, '*'); } catch (eTimeFwd) {}
      }
      return;
    }
    if (d.__couchTimeQuery) {
      if (isTop) {
        if (ev.source !== window) return;
      } else {
        if (ev.source !== window.parent) return;
      }
      var qid = String(d.__couchTimeQuery);
      var qpause = !!d.pause;
      try {
        var qv = bestVideo();
        if (qv) {
          var qwasPaused = true;
          try { qwasPaused = !!qv.paused; } catch (eTimeWasPaused) {}
          if (qpause) {
            try {
              queryPausedVideo = qv;
              queryPausedWasPlaying = !qwasPaused;
            } catch (eTimeTrack) {}
            try { qv.pause(); } catch (eTimePause) {}
          }
          var qt = Number(qv.currentTime) || 0;
          var qd = Number(qv.duration) || 0;
          var qr = null;
          try { qr = qv.getBoundingClientRect(); } catch (eTimeRect) {}
          var qurl = '';
          try { qurl = String(qv.currentSrc || qv.src || ''); } catch (eTimeUrl) {}
          var qrec = {
            __couchTimeReply: qid,
            t: qt,
            d: qd,
            paused: qwasPaused,
            ended: !!qv.ended,
            url: qurl,
            visible: isVisible(qv),
            area: qr ? (qr.width * qr.height) : 0
          };
          if (isTop) {
            if (!window.__couchStreamTimes) window.__couchStreamTimes = {};
            if (!window.__couchStreamTimes[qid]) window.__couchStreamTimes[qid] = [];
            window.__couchStreamTimes[qid].push(qrec);
          } else {
            try { window.parent.postMessage(qrec, '*'); } catch (eTimeReply) {}
          }
        }
      } catch (eTimeOwn) {}
      var qframes = childFrames();
      for (var qi = 0; qi < qframes.length; qi++) {
        try { qframes[qi].contentWindow.postMessage({ __couchTimeQuery: qid, pause: qpause }, '*'); } catch (eTimeChild) {}
      }
      return;
    }
    if (d.__couchNavCmd) {
      // Commands come from the app in the top frame itself or are routed down
      // from the parent frame. Ignore messages from arbitrary frames/pages.
      if (isTop) {
        if (ev.source !== window) return;
      } else {
        if (ev.source !== window.parent) return;
      }
      handleCommand(d);
    }
  });
})();
"""
}
