function couchAdblockRuntime(cfg, hiddenFn) {
  'use strict';

  cfg = cfg || {};
  var hideSelectors = cfg.hide || [];
  var exceptions = cfg.exceptions || [];
  var genericOn = !cfg.generichide;

  var STYLE_ID = '__couch_adblock_style';
  var MAX_SEEN = 12000;
  var MAX_PROCEDURAL = 800;
  var MAX_ROOTS = 800;
  var MIN_DELAY = 150;
  var MAX_DELAY = 1500;
  var filters = parseProcedural(cfg.procedural || []);

  var styleNode = null;
  var appliedSelectors = Object.create(null);
  var marks = [];
  var throttle = MIN_DELAY;
  var timer = null;
  var started = false;
  var observed = false;
  var domDirty = true;
  var scanAll = false;
  var pendingRoots = [];
  var seenClass = Object.create(null);
  var seenId = Object.create(null);
  var seenCount = 0;
  var pendingClass = [];
  var pendingId = [];

  function parseProcedural(raw) {
    var out = [];
    for (var i = 0; i < raw.length && out.length < MAX_PROCEDURAL; i++) {
      var f = raw[i];
      if (typeof f === 'string') {
        try { f = JSON.parse(f); } catch (e) { continue; }
      }
      if (!f || !f.selector || !f.selector.length) continue;
      out.push(f);
    }
    return out;
  }

  function toArray(list) {
    var out = [];
    if (!list) return out;
    for (var i = 0; i < list.length; i++) out.push(list[i]);
    return out;
  }

  function ensureStyle() {
    if (styleNode && styleNode.parentNode) return styleNode;
    var root = document.head || document.documentElement;
    if (!root) return null;
    var existing = document.getElementById(STYLE_ID);
    if (existing && existing.sheet) {
      styleNode = existing;
      return existing;
    }
    var node = document.createElement('style');
    node.id = STYLE_ID;
    node.type = 'text/css';
    try { root.appendChild(node); } catch (e) { return null; }
    styleNode = node;
    return node;
  }

  function applyCssRule(selector, declarations) {
    if (!selector) return;
    var key = declarations + '|' + selector;
    if (appliedSelectors[key]) return;
    var node = ensureStyle();
    if (!node) return;
    appliedSelectors[key] = 1;
    try {
      var sheet = node.sheet;
      if (sheet) {
        sheet.insertRule(selector + '{' + declarations + '}', sheet.cssRules.length);
      } else if (node.appendChild) {
        node.appendChild(document.createTextNode(selector + '{' + declarations + '}'));
      }
    } catch (e) {
      // A single unsupported selector must not prevent the remaining rules.
    }
  }

  function applyHideSelector(selector) {
    applyCssRule(selector, 'display:none!important');
  }

  function applyHideSelectors() {
    for (var i = 0; i < hideSelectors.length; i++) {
      applyHideSelector(hideSelectors[i]);
    }
  }

  function regexOrText(arg) {
    var input = String(arg == null ? '' : arg);
    if (input.length > 2 && input.charAt(0) === '/') {
      var end = input.lastIndexOf('/');
      if (end > 0) {
        try {
          var re = new RegExp(input.slice(1, end), input.slice(end + 1));
          return function (value) {
            re.lastIndex = 0;
            return re.test(value);
          };
        } catch (e) {
          // Invalid regex: fall back to plain substring matching.
        }
      }
    }
    return function (value) {
      return value.indexOf(input) !== -1;
    };
  }

  function stripQuotes(value) {
    var s = String(value == null ? '' : value).trim();
    if (s.length >= 2) {
      var first = s.charAt(0);
      var last = s.charAt(s.length - 1);
      if ((first === '"' && last === '"') || (first === "'" && last === "'")) {
        return s.slice(1, -1);
      }
    }
    return s;
  }

  function makeAttrTest(arg) {
    var raw = String(arg == null ? '' : arg).trim();
    var eq = raw.indexOf('=');
    if (eq < 0) {
      var onlyName = stripQuotes(raw);
      return function (el) {
        return !!(el && el.hasAttribute && el.hasAttribute(onlyName));
      };
    }
    var name = stripQuotes(raw.slice(0, eq).trim());
    var expected = stripQuotes(raw.slice(eq + 1).trim());
    var test = regexOrText(expected);
    return function (el) {
      if (!el || !el.hasAttribute || !el.hasAttribute(name)) return false;
      return test(el.getAttribute(name) || '');
    };
  }

  function makeCssTest(arg, pseudo) {
    var raw = String(arg == null ? '' : arg).trim();
    var colon = raw.indexOf(':');
    if (colon < 0) return function () { return false; };
    var prop = raw.slice(0, colon).trim();
    var expected = stripQuotes(raw.slice(colon + 1).trim());
    var test = regexOrText(expected);
    return function (el) {
      try {
        if (!window.getComputedStyle) return false;
        var style = window.getComputedStyle(el, pseudo || null);
        if (!style) return false;
        var value = style.getPropertyValue(prop);
        if (!value && style[prop] != null) value = String(style[prop]);
        if (test(value)) return true;
        return test(String(value).trim());
      } catch (e) {
        return false;
      }
    };
  }

  function makePathTest(arg) {
    var test = regexOrText(arg);
    return function () {
      var path = '';
      try { path = (location.pathname || '') + (location.search || ''); } catch (e) {}
      if (test(path)) return true;
      try { return test(location.pathname || ''); } catch (e) { return false; }
    };
  }

  function xpathNodes(expression, context) {
    var out = [];
    try {
      if (!document.evaluate || !window.XPathResult) return out;
      var result = document.evaluate(
        expression,
        context || document,
        null,
        window.XPathResult.ORDERED_NODE_SNAPSHOT_TYPE,
        null
      );
      for (var i = 0; i < result.snapshotLength; i++) {
        var node = result.snapshotItem(i);
        if (node && node.nodeType === 1) out.push(node);
      }
    } catch (e) {}
    return out;
  }

  function liftUpward(node, arg) {
    var text = String(arg == null ? '' : arg).trim();
    if (/^\d+$/.test(text)) {
      var count = parseInt(text, 10);
      var el = node;
      while (count-- > 0 && el) el = el.parentElement;
      return el;
    }
    try { return node.closest ? node.closest(text) : null; } catch (e) { return null; }
  }

  function filterNodes(nodes, predicate) {
    var out = [];
    for (var i = 0; i < nodes.length; i++) {
      try {
        if (predicate(nodes[i])) out.push(nodes[i]);
      } catch (e) {}
    }
    return out;
  }

  function evaluateFilter(filter) {
    var ops = filter.selector || [];
    var nodes = null;
    for (var i = 0; i < ops.length; i++) {
      var op = ops[i] || {};
      var type = op.type;
      var arg = op.arg;
      if (type === 'css-selector') {
        if (nodes === null) {
          try { nodes = toArray(document.querySelectorAll(arg)); } catch (e) { return []; }
        } else {
          nodes = filterNodes(nodes, function (el) {
            return !!(el && el.matches && el.matches(arg));
          });
        }
      } else if (type === 'has-text') {
        if (nodes === null) return [];
        var textTest = regexOrText(arg);
        nodes = filterNodes(nodes, function (el) {
          return textTest(el.textContent || '');
        });
      } else if (type === 'min-text-length') {
        if (nodes === null) return [];
        var min = parseInt(arg, 10) || 0;
        nodes = filterNodes(nodes, function (el) {
          return (el.textContent || '').length >= min;
        });
      } else if (type === 'matches-attr') {
        if (nodes === null) return [];
        var attrTest = makeAttrTest(arg);
        nodes = filterNodes(nodes, attrTest);
      } else if (type === 'matches-css' || type === 'matches-css-before' ||
          type === 'matches-css-after') {
        if (nodes === null) return [];
        var pseudo = type === 'matches-css-before' ? '::before' :
          (type === 'matches-css-after' ? '::after' : null);
        var cssTest = makeCssTest(arg, pseudo);
        nodes = filterNodes(nodes, cssTest);
      } else if (type === 'matches-path') {
        var pathTest = makePathTest(arg);
        if (!pathTest()) return [];
      } else if (type === 'upward') {
        if (nodes === null) return [];
        var lifted = [];
        for (var j = 0; j < nodes.length; j++) {
          var up = liftUpward(nodes[j], arg);
          if (up && lifted.indexOf(up) === -1) lifted.push(up);
        }
        nodes = lifted;
      } else if (type === 'xpath') {
        if (nodes === null) {
          nodes = xpathNodes(arg, document);
        } else {
          var evaluated = [];
          for (var k = 0; k < nodes.length; k++) {
            try {
              var boolResult = document.evaluate(
                arg,
                nodes[k],
                null,
                window.XPathResult.BOOLEAN_TYPE,
                null
              );
              if (boolResult.booleanValue) evaluated.push(nodes[k]);
            } catch (e) {}
          }
          nodes = evaluated;
        }
      } else {
        return [];
      }
      if (nodes !== null && !nodes.length) return [];
    }
    return nodes || [];
  }

  function applyAction(el, action) {
    if (!el) return false;
    if (!action) {
      if (el.style) el.style.setProperty('display', 'none', 'important');
      return true;
    }
    var type = action.type;
    if (type === 'remove') {
      if (el.parentNode) el.parentNode.removeChild(el);
      return true;
    }
    if (type === 'style') {
      if (el.style) el.style.cssText = (el.style.cssText || '') + ';' + (action.arg || '');
      return true;
    }
    if (type === 'remove-attr') {
      try { el.removeAttribute(action.arg); } catch (e) {}
      return true;
    }
    if (type === 'remove-class') {
      try { el.classList.remove(action.arg); } catch (e) {}
      return true;
    }
    return false;
  }

  function runProcedural() {
    var acted = false;
    for (var i = 0; i < filters.length; i++) {
      var filter = filters[i];
      var nodes;
      try { nodes = evaluateFilter(filter); } catch (e) { continue; }
      if (!marks[i] && typeof WeakSet === 'function') marks[i] = new WeakSet();
      var mark = marks[i];
      for (var j = 0; j < nodes.length; j++) {
        var el = nodes[j];
        if (mark && mark.has(el)) continue;
        if (mark) mark.add(el);
        if (applyAction(el, filter.action)) acted = true;
      }
    }
    return acted;
  }

  function noteElement(el) {
    if (!el || el.nodeType !== 1 || seenCount >= MAX_SEEN) return;
    var id = el.getAttribute && el.getAttribute('id');
    if (id && seenId[id] === undefined) {
      seenId[id] = 1;
      seenCount++;
      pendingId.push(id);
    }
    var cls = el.getAttribute && el.getAttribute('class');
    if (cls) {
      var parts = cls.split(/\s+/);
      for (var i = 0; i < parts.length && seenCount < MAX_SEEN; i++) {
        var part = parts[i];
        if (part && seenClass[part] === undefined) {
          seenClass[part] = 1;
          seenCount++;
          pendingClass.push(part);
        }
      }
    }
  }

  function collect(root) {
    if (!root || root.nodeType !== 1 || seenCount >= MAX_SEEN) return;
    noteElement(root);
    if (!root.querySelectorAll) return;
    var nodes = root.querySelectorAll('[class],[id]');
    for (var i = 0; i < nodes.length && seenCount < MAX_SEEN; i++) {
      noteElement(nodes[i]);
    }
  }

  function requestHidden(classes, ids) {
    if (!genericOn || typeof hiddenFn !== 'function') return [];
    if (!classes.length && !ids.length) return [];
    try {
      var raw = hiddenFn(
        JSON.stringify(classes),
        JSON.stringify(ids),
        JSON.stringify(exceptions)
      );
      if (!raw) return [];
      var arr = JSON.parse(String(raw));
      return Array.isArray(arr) ? arr : [];
    } catch (e) {
      return [];
    }
  }

  function flush() {
    if (!document.documentElement) return;
    var changed = domDirty;
    domDirty = false;

    if (genericOn) {
      var roots = pendingRoots;
      pendingRoots = [];
      if (scanAll) {
        scanAll = false;
        collect(document.documentElement);
      } else {
        for (var i = 0; i < roots.length; i++) collect(roots[i]);
      }
      if (pendingClass.length || pendingId.length) {
        var cls = pendingClass;
        var ids = pendingId;
        pendingClass = [];
        pendingId = [];
        var selectors = requestHidden(cls, ids);
        for (var j = 0; j < selectors.length; j++) {
          applyHideSelector(selectors[j]);
        }
      }
    }

    var acted = false;
    if (filters.length && changed) {
      acted = runProcedural();
      if (acted) domDirty = true;
    }
    if (acted) throttle = MIN_DELAY;
    else throttle = Math.min(throttle * 2, MAX_DELAY);
  }

  function schedule(delay) {
    if (timer !== null) return;
    if (!genericOn && !filters.length) return;
    timer = setTimeout(function () {
      timer = null;
      if (window.requestIdleCallback) {
        window.requestIdleCallback(flush, { timeout: 800 });
      } else {
        flush();
      }
    }, delay);
  }

  function observe() {
    if (observed || !document.documentElement) return;
    if (!genericOn && !filters.length) return;
    if (!window.MutationObserver) return;
    observed = true;
    var observer = new MutationObserver(function (records) {
      domDirty = true;
      if (genericOn) {
        for (var i = 0; i < records.length; i++) {
          var added = records[i].addedNodes;
          for (var j = 0; j < added.length; j++) {
            if (added[j].nodeType !== 1) continue;
            if (pendingRoots.length >= MAX_ROOTS) {
              pendingRoots = [];
              scanAll = true;
              break;
            }
            pendingRoots.push(added[j]);
          }
          if (scanAll) break;
        }
      }
      schedule(throttle);
    });
    observer.observe(document.documentElement, { childList: true, subtree: true });
  }

  function start() {
    if (started) return;
    if (!document.documentElement) {
      setTimeout(start, 16);
      return;
    }
    started = true;
    applyHideSelectors();
    observe();
    if (genericOn) {
      collect(document.documentElement);
    }
    domDirty = true;
    schedule(0);
    document.addEventListener('DOMContentLoaded', function () {
      domDirty = true;
      if (genericOn) collect(document.documentElement);
      schedule(0);
    }, { once: true });
  }

  start();
}
