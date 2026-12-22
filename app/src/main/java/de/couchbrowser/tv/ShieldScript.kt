package de.couchbrowser.tv

/**
 * Runtime protection against anti-adblock detection ("stealth" mode).
 *
 * Injected via document-start script before page scripts. Generic, with no reference
 * to individual websites:
 *  - typical ad/bait elements report visible dimensions to detectors
 *  - window.open, getComputedStyle & co. look like unmodified browser APIs to detectors
 *  - known ad script globals are pre-populated
 *  - overlay notices such as "Adblocker detected / not allowed" are hidden
 *    without changing the rest of the page
 */
internal object ShieldScript {

    const val JS = """
(function () {
  if (window.__couchShield) return;

  var win = window;
  var doc = document;

  // ---------------------------------------------------------------------------------------
  // Native-looking wrappers (Function.prototype.toString)
  // ---------------------------------------------------------------------------------------
  var origToString = Function.prototype.toString;
  var fakeNative = new WeakMap();

  function disguise(fn, name) {
    try {
      if (name) Object.defineProperty(fn, 'name', { value: name, configurable: true });
    } catch (e) {}
    try {
      fakeNative.set(fn, 'function ' + (name || '') + '() { [native code] }');
    } catch (e) {}
    return fn;
  }

  try {
    var toStringPatched = disguise(function () {
      if (fakeNative.has(this)) {
        try { return fakeNative.get(this); } catch (e) {}
      }
      return origToString.call(this);
    }, 'toString');
    fakeNative.set(toStringPatched, 'function toString() { [native code] }');
    Function.prototype.toString = toStringPatched;
  } catch (e) {}

  // window.open remains a popup blocker but looks like the native function.
  try {
    win.open = disguise(function open() { return null; }, 'open');
  } catch (e) {}

  // ---------------------------------------------------------------------------------------
  // Known globals whose absence is treated as an adblocker
  // ---------------------------------------------------------------------------------------
  function defineLazy(name, value) {
    try {
      if (name in win) return;
      Object.defineProperty(win, name, {
        configurable: true, enumerable: false, writable: true, value: value
      });
    } catch (e) {
      try { if (!(name in win)) win[name] = value; } catch (e2) {}
    }
  }
  defineLazy('adsbygoogle', { push: function () {}, loaded: true, loaded_ads: 0 });
  defineLazy('canRunAds', true);
  defineLazy('google_ad_status', 1);

  // Some pages treat missing google.ima (IMA SDK not loaded/blocked) as an adblocker.
  // Neutral placeholder; a real SDK loaded later overwrites it via setter.
  try {
    if (typeof win.google !== 'object' || win.google === null) win.google = {};
    if (!Object.prototype.hasOwnProperty.call(win.google, 'ima')) {
      var imaStub = {
        AdDisplayContainer: function () { this.initialize = function () {}; },
        AdsLoader: function () { this.addEventListener = function () {}; this.requestAds = function () {}; },
        AdsRequest: function () {},
        AdsRenderingSettings: function () {},
        AdError: function () {},
        settings: { locale: 'de' },
        VERSION: '3.0.0'
      };
      try {
        Object.defineProperty(win.google, 'ima', {
          configurable: true,
          enumerable: true,
          get: function () { return imaStub; },
          set: function (v) { if (v && typeof v === 'object') imaStub = v; }
        });
      } catch (e) {
        try { win.google.ima = imaStub; } catch (e2) {}
      }
    }
  } catch (e) {}

  // ---------------------------------------------------------------------------------------
  // Bait elements (typical ad placeholders that detectors check for visibility)
  // ---------------------------------------------------------------------------------------
  var BAIT_SELECTOR = [
    'ins.adsbygoogle', '.adsbygoogle', '.adsbox', '.ads-box', '.adbox',
    '.ad-banner', '.adbanner', '.banner-ad', '.banner-ads', '.ad-banner-top',
    '.ad-unit', '.ad-slot', '.ad-container', '.ad-wrapper', '.ad-placement',
    '.ad-placeholder', '.advert', '.advertisement', '#ad', '#ads', '#adbox',
    '#adBanner', '#adsbox', '#ad-banner', '#advertisement',
    '[id*="adblock" i]', '[class*="adblock" i]',
    '[id*="ad-block" i]', '[class*="ad-block" i]',
    '[id*="adsbygoogle" i]', '[class*="adsbygoogle" i]',
    '[id^="google_ads" i]', '[id*="google_ads_iframe" i]',
    'iframe[src*="googlesyndication"]', 'iframe[src*="doubleclick"]',
    '[data-ad]', '[data-ad-slot]', '[data-google-query-id]',
    '[aria-label="Advertisement"]'
  ].join(',');

  // Bait status is queried by getBoundingClientRect/getComputedStyle wrappers on
  // almost every measurement; cache selector matches briefly so navigation and
  // page scripts do not pay the full selector match repeatedly.
  var baitCache = (typeof WeakMap === 'function') ? new WeakMap() : null;
  function isBait(el) {
    if (!el || el.nodeType !== 1 || !el.matches) return false;
    var t = Date.now();
    if (baitCache) {
      try {
        var cached = baitCache.get(el);
        if (cached && (t - cached.t) < 1500) return cached.v;
      } catch (e) {}
    }
    var value = false;
    try { value = el.matches(BAIT_SELECTOR); } catch (e) {}
    if (baitCache) {
      try { baitCache.set(el, { v: value, t: t }); } catch (e) {}
    }
    return value;
  }

  function wrapGetter(obj, prop, fake) {
    if (!obj) return;
    try {
      var d = Object.getOwnPropertyDescriptor(obj, prop);
      if (!d || typeof d.get !== 'function' || !d.configurable) return;
      var orig = d.get;
      var getter = function () {
        var el = this;
        if (isBait(el)) {
          try {
            var v = orig.call(el);
            if (!(v > 0)) return typeof fake === 'function' ? fake() : fake;
            return v;
          } catch (e) {}
        }
        return orig.call(el);
      };
      Object.defineProperty(obj, prop, {
        configurable: true,
        enumerable: d.enumerable,
        get: disguise(getter, 'get ' + prop)
      });
    } catch (e) {}
  }

  var HEP = win.HTMLElement && win.HTMLElement.prototype;
  var EP = win.Element && win.Element.prototype;

  if (HEP) {
    wrapGetter(HEP, 'offsetHeight', 12);
    wrapGetter(HEP, 'offsetWidth', 12);
    wrapGetter(HEP, 'offsetParent', function () { return doc.body || doc.documentElement; });
  }
  if (EP) {
    wrapGetter(EP, 'clientHeight', 12);
    wrapGetter(EP, 'clientWidth', 12);
    wrapGetter(EP, 'scrollHeight', 12);
    wrapGetter(EP, 'scrollWidth', 12);

    try {
      var origGBR = EP.getBoundingClientRect;
      if (origGBR) {
        var makeRect = function () {
          try {
            if (typeof win.DOMRect === 'function') return new win.DOMRect(0, 0, 12, 12);
          } catch (e) {}
          return {
            x: 0, y: 0, left: 0, top: 0, right: 12, bottom: 12, width: 12, height: 12,
            toJSON: function () { return this; }
          };
        };
        EP.getBoundingClientRect = disguise(function getBoundingClientRect() {
          var r = origGBR.call(this);
          if (isBait(this) && (!r || !(r.width > 0) || !(r.height > 0))) return makeRect();
          return r;
        }, 'getBoundingClientRect');
      }
    } catch (e) {}

    try {
      var origCheck = EP.checkVisibility;
      if (typeof origCheck === 'function') {
        EP.checkVisibility = disguise(function checkVisibility() {
          if (isBait(this)) return true;
          return origCheck.apply(this, arguments);
        }, 'checkVisibility');
      }
    } catch (e) {}
  }

  // getComputedStyle returns visible values for bait elements.
  try {
    var origGCS = win.getComputedStyle;
    if (typeof origGCS === 'function' && typeof win.Proxy === 'function') {
      win.getComputedStyle = disguise(function getComputedStyle(el, pseudo) {
        var cs = origGCS.call(win, el, pseudo);
        if (!el || !isBait(el)) return cs;
        try {
          return new win.Proxy(cs, {
            get: function (target, prop) {
              try {
                if (prop === 'display') {
                  var d = target.getPropertyValue('display');
                  return (!d || d === 'none') ? 'block' : d;
                }
                if (prop === 'visibility') {
                  var v = target.getPropertyValue('visibility');
                  return (!v || v === 'hidden' || v === 'collapse') ? 'visible' : v;
                }
                if (prop === 'opacity') {
                  var o = parseFloat(target.getPropertyValue('opacity'));
                  return (!isNaN(o) && o < 0.05) ? '1' : target.getPropertyValue('opacity');
                }
                if (prop === 'getPropertyValue') {
                  return disguise(function (name) {
                    var key = String(name).toLowerCase();
                    if (key === 'display') {
                      var d2 = target.getPropertyValue(name);
                      return (!d2 || d2 === 'none') ? 'block' : d2;
                    }
                    if (key === 'visibility') {
                      var v2 = target.getPropertyValue(name);
                      return (!v2 || v2 === 'hidden' || v2 === 'collapse') ? 'visible' : v2;
                    }
                    if (key === 'opacity') {
                      var o2 = parseFloat(target.getPropertyValue(name));
                      return (!isNaN(o2) && o2 < 0.05) ? '1' : target.getPropertyValue(name);
                    }
                    return target.getPropertyValue(name);
                  }, 'getPropertyValue');
                }
                var val = target[prop];
                if (typeof val === 'function') return val.bind(target);
                return val;
              } catch (e) {
                try { return target[prop]; } catch (e2) { return undefined; }
              }
            }
          });
        } catch (e) {
          return cs;
        }
      }, 'getComputedStyle');
    }
  } catch (e) {}

  // ---------------------------------------------------------------------------------------
  // Hide anti-adblock notices (overlays)
  // ---------------------------------------------------------------------------------------
  var TEXT_RE = /(ad[\s\-_]*block(?:er|ers|ing|s)?|werbe[\s\-_]*block(?:er|ers)?|blockadblock|adblockdetect(?:or|ion)?|(?:disable|deactivate|turn\s+off|deaktiviere)[^.]{0,40}(?:ad[\s\-_]?block|werbe[\s\-_]?block)|(?:ad[\s\-_]?block|werbe[\s\-_]?block)[^.]{0,40}(?:not\s+allowed|detected|enabled|active|erkannt|nicht\s+erlaubt|aktiv))/i;

  var STRONG_RE = /(not\s+allowed|detected|nicht\s+erlaubt|erkannt|deaktivier|disable|deactivate|turn\s+off|blockadblock)/i;

  var suppressed = [];

  function viewportArea() {
    return Math.max(1, (win.innerWidth || 1) * (win.innerHeight || 1));
  }

  function attr(el, name) {
    try { return el.getAttribute(name) || ''; } catch (e) { return ''; }
  }

  function isElementOverlay(el, strong) {
    if (!el || el.nodeType !== 1) return false;
    if (el === doc.body || el === doc.documentElement) return false;
    var cs;
    try { cs = origGCS.call(win, el); } catch (e) { return false; }
    if (!cs) return false;
    if (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse') return false;
    if (parseFloat(cs.opacity) < 0.05) return false;

    var tag = el.tagName;
    var role = attr(el, 'role').toLowerCase();
    var modal = role === 'dialog' || role === 'alertdialog' ||
      attr(el, 'aria-modal') === 'true' || tag === 'DIALOG';
    var pos = cs.position;
    if (pos !== 'fixed' && pos !== 'absolute' && !modal) return false;

    var r;
    try { r = el.getBoundingClientRect(); } catch (e) { return false; }
    if (!r || !(r.width >= 4) || !(r.height >= 4)) return false;
    var covers = (r.width * r.height) / viewportArea();

    if (modal && (covers >= 0.02 || pos === 'fixed')) return true;
    if (pos === 'fixed' && covers >= (strong ? 0.005 : 0.06)) return true;
    if (pos === 'absolute' && covers >= (strong ? 0.04 : 0.15)) return true;
    return false;
  }

  function hideEl(el) {
    try {
      el.setAttribute('data-couch-suppressed', '1');
      el.style.setProperty('visibility', 'hidden', 'important');
      el.style.setProperty('opacity', '0', 'important');
      el.style.setProperty('pointer-events', 'none', 'important');
      suppressed.push(el);
    } catch (e) {}
  }

  function suppress(el) {
    if (!el || attr(el, 'data-couch-suppressed') === '1') return;
    hideEl(el);

    // Also hide associated textless backdrop/overlay siblings.
    try {
      var parent = el.parentElement;
      if (parent) {
        var kids = parent.children;
        var area = viewportArea();
        for (var i = 0; i < kids.length; i++) {
          var k = kids[i];
          if (!k || k === el || k.nodeType !== 1) continue;
          if (attr(k, 'data-couch-suppressed') === '1') continue;
          var kt = (k.textContent || '').replace(/\s+/g, '').trim();
          if (kt.length > 5) continue;
          var cls = attr(k, 'class') + ' ' + attr(k, 'id');
          if (!/(backdrop|overlay|mask|scrim|shadow)/i.test(cls)) continue;
          var kcs;
          try { kcs = origGCS.call(win, k); } catch (e) { continue; }
          if (!kcs || (kcs.position !== 'fixed' && kcs.position !== 'absolute')) continue;
          var kr;
          try { kr = k.getBoundingClientRect(); } catch (e) { continue; }
          if (kr && (kr.width * kr.height) / area >= 0.5) hideEl(k);
        }
      }
    } catch (e) {}

    // Release the page scroll lock.
    try {
      var html = doc.documentElement;
      var body = doc.body;
      if (html) {
        var hcs = origGCS.call(win, html);
        if (hcs && hcs.overflow === 'hidden') html.style.setProperty('overflow', 'auto', 'important');
      }
      if (body) {
        var bcs = origGCS.call(win, body);
        if (bcs && bcs.overflow === 'hidden') body.style.setProperty('overflow', 'auto', 'important');
      }
    } catch (e) {}
  }

  function findOverlayForText(el, strong) {
    var best = null;
    var node = el;
    for (var depth = 0; node && node.nodeType === 1 && depth < 12; depth++) {
      if (node === doc.body || node === doc.documentElement) break;
      if (attr(node, 'data-couch-suppressed') === '1') return null;
      if (isElementOverlay(node, strong)) {
        var hasMedia = false;
        try { hasMedia = !!(node.querySelector && node.querySelector('video,canvas')); } catch (e) {}
        if (!hasMedia) best = node;
      }
      node = node.parentElement;
    }
    return best;
  }

  function scanTextNode(textNode) {
    var value = textNode && textNode.nodeValue;
    if (!value || value.length < 4 || value.length > 900) return false;
    if (!TEXT_RE.test(value)) return false;
    var parent = textNode.parentElement;
    if (!parent) return false;
    var tag = parent.tagName;
    if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT' || tag === 'TEXTAREA') return false;
    if (suppressed.length >= 12) return false;

    try { if (parent.closest && parent.closest('[data-couch-suppressed]')) return false; } catch (e) {}
    var strong = STRONG_RE.test(value);
    var best = findOverlayForText(parent, strong);
    if (!best) return false;

    var full;
    try { full = (best.textContent || '').replace(/\s+/g, ' ').trim(); } catch (e) { full = value; }
    if (full.length > 1200 || !TEXT_RE.test(full)) return false;
    suppress(best);
    return true;
  }

  function scanTexts(root, budget) {
    if (!root || typeof doc.createTreeWalker !== 'function') return 0;
    var hits = 0;
    try {
      var walker = doc.createTreeWalker(root, 4, null, false);
      var node;
      var seen = 0;
      while ((node = walker.nextNode()) && seen < budget) {
        seen++;
        if (scanTextNode(node)) hits++;
        if (suppressed.length >= 12) break;
      }
    } catch (e) {}
    return hits;
  }

  function reapply() {
    for (var i = 0; i < suppressed.length; i++) {
      var el = suppressed[i];
      if (!el) continue;
      if (!doc.documentElement.contains(el)) {
        suppressed.splice(i, 1);
        i--;
        continue;
      }
      try {
        if (attr(el, 'data-couch-suppressed') !== '1') el.setAttribute('data-couch-suppressed', '1');
        var vis = el.style.getPropertyValue('visibility');
        var prio = el.style.getPropertyPriority('visibility');
        if (vis !== 'hidden' || prio !== 'important') {
          el.style.setProperty('visibility', 'hidden', 'important');
          el.style.setProperty('opacity', '0', 'important');
          el.style.setProperty('pointer-events', 'none', 'important');
        }
      } catch (e) {}
    }
  }

  // ---------------------------------------------------------------------------------------
  // Observe new / changed nodes
  // ---------------------------------------------------------------------------------------
  var pending = [];
  var pendingSet = (typeof WeakSet === 'function') ? new WeakSet() : null;
  var scheduled = false;

  function processPending() {
    scheduled = false;
    var list = pending;
    pending = [];
    pendingSet = (typeof WeakSet === 'function') ? new WeakSet() : null;
    if (!doc.body) return;
    // Bound the work per batch so pages with constant attribute/style churn
    // (video players, counters) cannot repeatedly block the JS thread.
    for (var i = 0; i < list.length && i < 12; i++) {
      var n = list[i];
      try {
        if (!n || !doc.documentElement.contains(n)) continue;
        if (n.nodeType === 1) scanTexts(n, 1200);
        else if (n.nodeType === 3 && n.parentElement) scanTexts(n.parentElement, 1200);
      } catch (e) {}
    }
    reapply();
  }

  function queueNode(node) {
    if (!node) return;
    if (pendingSet) {
      if (pendingSet.has(node)) return;
      try { pendingSet.add(node); } catch (e) {}
    }
    if (pending.length < 80) pending.push(node);
    if (scheduled) return;
    scheduled = true;
    setTimeout(processPending, 450);
  }

  function installObserver() {
    if (!win.MutationObserver || !doc.body) return;
    try {
      var obs = new win.MutationObserver(function (records) {
        for (var i = 0; i < records.length; i++) {
          var r = records[i];
          if (r.type === 'childList') {
            for (var j = 0; j < r.addedNodes.length; j++) {
              var n = r.addedNodes[j];
              if (n.nodeType === 1) queueNode(n);
              else if (n.nodeType === 3 && n.parentElement) queueNode(n.parentElement);
            }
          } else if (r.type === 'attributes' && r.target && r.target.nodeType === 1) {
            queueNode(r.target);
          }
        }
      });
      obs.observe(doc.body, {
        childList: true,
        subtree: true,
        attributes: true,
        attributeFilter: ['style', 'class', 'hidden', 'open']
      });
    } catch (e) {}
  }

  var started = false;

  function scanAll() {
    if (!doc.body) return;
    scanTexts(doc.body, 20000);
    reapply();
  }

  function start() {
    if (started) return;
    started = true;
    installObserver();
    scanAll();
    setTimeout(scanAll, 900);
    setTimeout(scanAll, 2600);
    setInterval(reapply, 1200);
  }

  win.__couchShield = {
    version: 1,
    isBait: isBait,
    isHidden: function (el) {
      try { return !!(el && el.closest && el.closest('[data-couch-suppressed]')); } catch (e) { return false; }
    },
    // Unwrapped primitives for internal scripts (NavScript/BridgeScript) that
    // must not pay for page-facing proxies or selector matching on every call.
    rawStyle: function (el) {
      try {
        return origGCS ? origGCS.call(win, el) : win.getComputedStyle(el);
      } catch (e) { return null; }
    },
    rawRect: function (el) {
      try {
        if (origGBR) return origGBR.call(el);
        return el.getBoundingClientRect();
      } catch (e) { return null; }
    },
    scan: scanAll
  };

  if (doc.readyState === 'loading') {
    doc.addEventListener('DOMContentLoaded', start, { once: true });
  } else {
    start();
  }
})();
"""
}
