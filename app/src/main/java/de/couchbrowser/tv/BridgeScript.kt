package de.couchbrowser.tv

/**
 * Generischer Brueckenskript, der per Document-Start-Script in jedem Frame laeuft
 * (auch in cross-origin iframes eingebetteter Player).
 *
 * - Meldet der App den Fokus-Zustand innerhalb des Frames per Konsolen-Marker:
 *   0 = kein Bedienelement, 1 = Bedienelement in der unteren Leiste,
 *   2 = offenes Menue/Dropdown, 3 = sonstiges Bedienelement, 4 = Zeitleisten-Slider.
 * - Fuehrt generische Befehle der App aus (Fokus-Schritt wie Tab, Menue-Tasten,
 *   Aktivieren, Spulen, Play/Pause) und leitet sie an den fokussierten bzw.
 *   verschachtelte Frames weiter.
 * - Zeichnet bei Tastatur-Navigation einen sichtbaren Fokusrahmen um das aktive
 *   Element, auch wenn der Player selbst keinen eigenen Fokus-Stil mitbringt.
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

  try {
    var st = document.createElement('style');
    st.textContent = '.__couchFocus{outline:3px solid #4d90fe !important;outline-offset:2px !important;}';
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

  function clearRing() {
    if (!ringEl) return;
    try { ringEl.classList.remove(RING_CLASS); } catch (e) {}
    ringEl = null;
  }

  function setRing(el) {
    clearRing();
    if (!el || !el.classList) return;
    try { el.classList.add(RING_CLASS); ringEl = el; } catch (e) {}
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
      // Nur wenn in diesem Dokument selbst nichts fokussiert ist, an das
      // Seiten-Vollbild-iframe weiterreichen (z. B. nach einem Moduswechsel).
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

  function bestVideo() {
    try {
      var vs = document.querySelectorAll('video');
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
      if (ti !== null && Number(ti) < 0) continue;
      var tag = (e.tagName || '').toLowerCase();
      if (tag === 'input' && e.type === 'hidden') continue;
      // Grosse, nicht-interaktive Container (z. B. der Player-Rahmen selbst) ueberspringen.
      if (!isControlElement(e)) {
        try {
          var rr = e.getBoundingClientRect();
          if ((rr.width * rr.height) >= (vw * vh * 0.4)) continue;
        } catch (x) {}
      }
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

  // Loest die gleiche Aktivitaet aus wie ein natives Druecken der Tab-Taste:
  // Player blenden ihre Bedienleiste ein und aktivieren ihren Tastatur-Fokus-Stil.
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
      // Waehrend die Bedienleiste noch einblendet, nur die Richtung vormerken.
      pendingFocusDir = dir;
      return true;
    }
    if (focusStepOnce(dir)) return true;
    // Die Bedienleiste wird nach dem Tab-Impuls erst im naechsten Frame sichtbar
    // (CSS-Transition). Deshalb kurz warten und den Schritt dann erneut versuchen.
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

  // Schickt eine echte Tastenfolge (keydown+keyup) an das fokussierte Element, damit
  // Menues ihre eigene Tastatur-Navigation inkl. Auto-Scroll ausfuehren.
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
    // Klick mit echten Koordinaten in der Elementmitte senden: manche Player
    // ignorieren programmatische Klicks ohne Position (pageX/pageY == 0).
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
      // Ein offenes Menue/Dropdown vor dem Fokus-Reset schliessen, damit es nach
      // einem Moduswechsel nicht ohne Fokus und ohne Tastatursteuerung offen bleibt.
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
    if (cmd === 'resetFocus') {
      // Liegt der Fokus im Top-Frame auf dem Vollbild-iframe, den Reset dorthin
      // weiterreichen, damit der iframe-Fokus selbst erhalten bleibt.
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
    // Offenes Overlay-Menue: naher Vorfahr (z. B. die Menue-Leiste) enthaelt ein
    // sichtbares Menu/Listbox. Bei geschlossenem Menue ist dieses nicht sichtbar.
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
      // Fokus liegt auf einem Unterframe: der meldet seinen Fokus selbst.
      if (tag === 'iframe' || tag === 'frame') return -1;
      var r = a.getBoundingClientRect();
      if (!r || r.width <= 0 || r.height <= 0) return 0;
      var vw = window.innerWidth || 1;
      var vh = window.innerHeight || 1;
      // Grosse, nicht-interaktive Container (z. B. der Player-Rahmen) gelten als
      // "kein Bedienelement fokussiert".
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
    cancelPendingFocus();
    try {
      var t = ev && ev.target;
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

  window.addEventListener('message', function (ev) {
    var d = ev && ev.data;
    if (!d || typeof d !== 'object') return;
    if (d.__couchNavFocus !== undefined) {
      if (window.top === window) {
        var st = Number(d.__couchNavFocus);
        if (!isNaN(st)) logFocus(st);
      }
      return;
    }
    if (d.__couchNavNoFocus !== undefined) {
      if (window.top === window) {
        try { console.log(NO_FOCUS_MARKER); } catch (e) {}
      }
      return;
    }
    if (d.__couchNavCmd) handleCommand(d);
  });
})();
"""
}
