package de.couchbrowser.tv

/**
 * Generischer Wiedergabe-Optimierer fuer schnelle Wiedergabe (z. B. 2x) in eingebetteten Playern.
 *
 * 1) Frame-Kick: Auf schwachen Android-TV-Geraeten (MediaTek-Decoder + Mali-GPU unter
 *    WebView/Chromium) kann der Videopfad bei playbackRate > 1 in einen Zustand geraten, in dem
 *    der Decoder Rueckstau meldet und ein grosser Teil der Bilder verworfen wird. Ein kurzer,
 *    stummer, schwarzer Zweit-Decoder (8x8 px, 2 s, lokales MP4 als Data-URI) laesst den
 *    Video-/Display-Pfad neu konfigurieren; danach laeuft die Wiedergabe wieder mit voller
 *    Geschwindigkeit. Der Geschwindigkeitswechsel wird um maximal ~700 ms zurueckgestellt, bis
 *    der Mini-Decoder spielt und Bilder liefert.
 *
 * 2) A/V-Sync: Chromium verrechnet beim Android-Audio-Sink (Java-AudioTrackOutputStream) die
 *    Geraete-Ausgabe-Latenz nicht (nur den App-Puffer); auf TV-Geraeten mit HDMI-eARC liegt
 *    darueber hinaus ~150 ms HAL-Latenz. Bei 2x laeuft das Bild dadurch hoerbar vor dem Ton.
 *    Fuer MSE-Streams mit eigenem Audio-SourceBuffer wird das Audio in ein zweites, verstecktes
 *    Audio-Element gespiegelt. Der Spiegel laeuft staendig stumm mit (Decoder/WSOLA bleiben
 *    warm), wird beim Umschalten auf >1x um rate * 150 ms voraus positioniert und hoerbar
 *    geschaltet; der Original-Ton liegt dabei auf einem WebAudio-Gain von 0. Faellt der
 *    Spiegel aus oder wechselt die Quelle, wird das Originalaudio sofort wieder hoerbar.
 *
 * Das Skript ist voellig generisch: Es beobachtet nur <video>, MediaSource und SourceBuffer,
 * benoetigt kein Netzwerk und kein Seitenwissen. DRM-geschuetzte Inhalte bleiben unberuehrt.
 */
internal object VideoBoostScript {
    // 320x180, 15 fps, 2 s, H.264 Baseline, schwarz, ohne Audio (ca. 2,6 KB).
    private const val KICK_MP4_B64 = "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"

    val JS = """
(function () {
  if (window.__couchVideoBoost) return;
  window.__couchVideoBoost = true;

  // Generischer Wiedergabe-Optimierer fuer schnelle Wiedergabe (z. B. 2x).
  //
  // 1) Frame-Kick: Auf schwachen TV-Geraeten kann der WebView-Videopfad bei
  //    playbackRate > 1 in einen Zustand mit massiven Frame-Verwuerfen und
  //    einbrechender Geschwindigkeit geraten. Ein kurzer, stummer, schwarzer
  //    Zweit-Decoder (8x8 px, 2 s, lokales MP4 als Data-URI) laesst den
  //    Video-/Display-Pfad neu konfigurieren.
  //
  // 2) A/V-Sync: Chromium verrechnet beim Android-Audio-Sink die Geraete-
  //    Ausgabe-Latenz nicht (nur den App-Puffer); auf TV-Geraeten mit HDMI-eARC
  //    liegt darueber hinaus ~150 ms HAL-Latenz. Bei 2x laeuft das Bild dadurch
  //    hoerbar vor dem Ton. Fuer MSE-Streams mit eigenem Audio-SourceBuffer wird
  //    das Audio in ein zweites, verstecktes Audio-Element gespiegelt. Der
  //    Spiegel laeuft staendig stumm mit (damit Decoder/WSOLA warm sind) und
  //    wird beim Umschalten auf >1x um rate * Vorlauf (App-Einstellung, Standard
  //    0,22 s) voraus positioniert und hoerbar geschaltet; der Original-Ton wird
  //    ueber einen WebAudio-Gain auf 0 gelegt. Haengt der Spiegel (Pufferluecke,
  //    Spulen, Nachladen) oder wechselt die Quelle, wird das Originalaudio sofort
  //    wieder hoerbar und der Spiegel danach automatisch sauber uebernommen.
  //
  // Voellig generisch: beobachtet nur <video>, MediaSource und SourceBuffer,
  // kein Netzwerk, kein Seitenwissen. DRM-geschuetzte Inhalte bleiben unberuehrt.
  var B64 = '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';
  var MIN_RATE = 1.2;
  var syncLatency = 0.20;
  var SYNC_MIN = 0.02;
  var SYNC_MAX = 3.0;
  var SYNC_DEFAULT = 0.20;

  // App-seitig einstellbarer Ton-Vorlauf (Sekunden) inkl. Weitergabe an verschachtelte Frames.
  function setSyncLatency(v) {
    var n = Number(v);
    if (!isFinite(n)) return;
    syncLatency = Math.max(SYNC_MIN, Math.min(SYNC_MAX, n));
  }
  function broadcastSyncLatency() {
    try {
      var fr = window.frames;
      for (var i = 0; i < fr.length; i++) {
        try { fr[i].postMessage({ __couchLat: syncLatency }, '*'); } catch (e) {}
      }
    } catch (e) {}
  }
  try {
    window.__couchSetSyncLatency = function (v) {
      setSyncLatency(v);
      broadcastSyncLatency();
    };
    window.addEventListener('message', function (e) {
      var d = e && e.data;
      if (!d || typeof d !== 'object') return;
      if (typeof d.__couchLat === 'number') {
        setSyncLatency(d.__couchLat);
        broadcastSyncLatency();
      } else if (d.__couchLatNeed) {
        try { if (e.source) e.source.postMessage({ __couchLat: syncLatency }, '*'); } catch (err) {}
      }
    });
    if (window.parent && window.parent !== window) {
      window.parent.postMessage({ __couchLatNeed: true }, '*');
    }
  } catch (e) {}
  var KICK_ID = '__couchBoostKick';
  var lastKick = 0;
  var active = null;
  var retryKicks = 0;
  var samples = (typeof WeakMap === 'function') ? new WeakMap() : null;
  var rateDesc = null;
  var pendingRate = null;

  function isKick(v) { return !!(v && v.id === KICK_ID); }
  function isFast(v) { return !!(v && !isKick(v) && v.playbackRate >= MIN_RATE); }

  function anyFastPlaying() {
    var vids = document.querySelectorAll('video');
    for (var i = 0; i < vids.length; i++) {
      var v = vids[i];
      if (isFast(v) && !v.paused && !v.ended) return true;
    }
    return false;
  }

  // =====================================================================================
  // MSE-Audio-Spiegel (A/V-Sync-Kompensation)
  // =====================================================================================
  var mirrorByMs = (typeof WeakMap === 'function') ? new WeakMap() : null;
  var sbAudioInfo = (typeof WeakMap === 'function') ? new WeakMap() : null;
  var blobToMs = (typeof Map === 'function') ? new Map() : null;
  var SYNC_MAX_QUEUE_BYTES = 12000000;

  function isAudioMime(mime) {
    return String(mime || '').toLowerCase().indexOf('audio/') === 0;
  }

  try {
    if (blobToMs && typeof URL !== 'undefined' && URL.createObjectURL) {
      var origCreateObjectURL = URL.createObjectURL;
      URL.createObjectURL = function (obj) {
        var url = origCreateObjectURL.apply(URL, arguments);
        try {
          if (typeof MediaSource !== 'undefined' && obj && (obj instanceof MediaSource)) {
            blobToMs.set(url, obj);
          }
        } catch (e) {}
        return url;
      };
      window.__couchOrigCreateObjectURL = origCreateObjectURL;
      if (URL.revokeObjectURL) {
        var origRevokeObjectURL = URL.revokeObjectURL;
        URL.revokeObjectURL = function (url) {
          try { blobToMs.delete(url); } catch (e) {}
          return origRevokeObjectURL.apply(URL, arguments);
        };
      }
    }
  } catch (e) {}

  function mirrorAttachElement(rec) {
    if (rec.attached) return;
    var parent = document.body || document.documentElement;
    if (!parent) return;
    try {
      parent.appendChild(rec.el);
      rec.attached = true;
    } catch (e) {}
  }

  function mirrorPump(rec) {
    if (!rec || rec.failed || !rec.mSB) return;
    try {
      while (rec.queue.length && !rec.mSB.updating && rec.mSrc.readyState === 'open') {
        var op = rec.queue.shift();
        if (op.type === 'append') {
          try { rec.mSB.timestampOffset = op.offset; } catch (e) {}
          rec.mSB.appendBuffer(op.data);
        } else if (op.type === 'remove') {
          rec.mSB.remove(op.start, op.end);
        } else if (op.type === 'abort') {
          rec.mSB.abort();
        }
      }
    } catch (e) {
      rec.failed = true;
      rec.queue.length = 0;
    }
  }

  function registerSourceBuffer(ms, sb, mime) {
    try {
      if (!mirrorByMs || !sbAudioInfo || !ms || !sb) return;
      if (!isAudioMime(mime)) return;
      if (mirrorByMs.has(ms)) return;
      var mms;
      try { mms = new MediaSource(); } catch (e) { return; }
      var creator = window.__couchOrigCreateObjectURL || URL.createObjectURL;
      var url = creator.call(URL, mms);
      var el = document.createElement('audio');
      el.preload = 'auto';
      el.controls = false;
      el.muted = true;
      el.tabIndex = -1;
      el.setAttribute('aria-hidden', 'true');
      el.setAttribute('data-tv-sync-mirror', '1');
      el.style.cssText = 'position:fixed;left:-20px;top:-20px;width:1px;height:1px;opacity:0.01;pointer-events:none;';
      el.src = url;
      var rec = {
        mime: mime, origSB: sb, mSrc: mms, mSB: null, el: el, queue: [], queuedBytes: 0,
        failed: false, attached: false
      };
      try { el.addEventListener('error', function () { rec.failed = true; rec.queue.length = 0; }); } catch (e) {}
      mirrorByMs.set(ms, rec);
      sbAudioInfo.set(sb, rec);
      mirrorAttachElement(rec);
      try {
        mms.addEventListener('sourceopen', function () {
          try {
            if (rec.failed || rec.mSB) return;
            var origAdd = MediaSource.prototype.__couchOrigAddSourceBuffer;
            if (!origAdd) { rec.failed = true; return; }
            var msb = origAdd.call(mms, rec.mime);
            rec.mSB = msb;
            msb.addEventListener('updateend', function () { mirrorPump(rec); });
            msb.addEventListener('error', function () { rec.failed = true; rec.queue.length = 0; });
            mirrorPump(rec);
          } catch (e) { rec.failed = true; }
        });
      } catch (e) {}
    } catch (e) {}
  }

  try {
    if (mirrorByMs && sbAudioInfo && typeof MediaSource !== 'undefined' && MediaSource.prototype.addSourceBuffer) {
      var origAddSB = MediaSource.prototype.addSourceBuffer;
      MediaSource.prototype.__couchOrigAddSourceBuffer = origAddSB;
      MediaSource.prototype.addSourceBuffer = function (mime) {
        var sb = origAddSB.apply(this, arguments);
        try { registerSourceBuffer(this, sb, String(mime || '')); } catch (e) {}
        return sb;
      };
    }
  } catch (e) {}

  function enqueueMirror(rec, op, bytes) {
    try {
      if (!rec || rec.failed) return;
      if (rec.queuedBytes + (bytes || 0) > SYNC_MAX_QUEUE_BYTES && rec.queue.length > 0) {
        rec.failed = true;
        rec.queue.length = 0;
        return;
      }
      rec.queue.push(op);
      rec.queuedBytes += (bytes || 0);
      mirrorAttachElement(rec);
      mirrorPump(rec);
    } catch (e) { rec.failed = true; }
  }

  function copyBuffer(data) {
    try {
      if (data instanceof ArrayBuffer) return data.slice(0);
      if (data && data.buffer instanceof ArrayBuffer) {
        return data.buffer.slice(data.byteOffset || 0, (data.byteOffset || 0) + data.byteLength);
      }
    } catch (e) {}
    return null;
  }

  try {
    if (sbAudioInfo && typeof SourceBuffer !== 'undefined' && SourceBuffer.prototype) {
      var origAppend = SourceBuffer.prototype.appendBuffer;
      if (origAppend) {
        SourceBuffer.prototype.appendBuffer = function (data) {
          var res = origAppend.apply(this, arguments);
          try {
            var rec = sbAudioInfo.get(this);
            if (rec && !rec.failed) {
              var copy = copyBuffer(data);
              if (copy) enqueueMirror(rec, { type: 'append', data: copy, offset: this.timestampOffset }, copy.byteLength || 0);
              else rec.failed = true;
            }
          } catch (e) {}
          return res;
        };
      }
      var origRemove = SourceBuffer.prototype.remove;
      if (origRemove) {
        SourceBuffer.prototype.remove = function (start, end) {
          var res = origRemove.apply(this, arguments);
          try {
            var rec = sbAudioInfo.get(this);
            if (rec && !rec.failed) enqueueMirror(rec, { type: 'remove', start: start, end: end }, 0);
          } catch (e) {}
          return res;
        };
      }
      var origAbort = SourceBuffer.prototype.abort;
      if (origAbort) {
        SourceBuffer.prototype.abort = function () {
          var res = origAbort.apply(this, arguments);
          try {
            var rec = sbAudioInfo.get(this);
            if (rec && !rec.failed) enqueueMirror(rec, { type: 'abort' }, 0);
          } catch (e) {}
          return res;
        };
      }
    }
  } catch (e) {}

  function findMirrorForVideo(v) {
    try {
      if (!mirrorByMs) return null;
      var ms = null;
      try {
        if (v.srcObject && typeof MediaSource !== 'undefined' && (v.srcObject instanceof MediaSource)) ms = v.srcObject;
      } catch (e) {}
      if (!ms) {
        var src = v.currentSrc || v.src || '';
        if (src.indexOf('blob:') === 0 && blobToMs) ms = blobToMs.get(src) || null;
      }
      if (!ms) return null;
      var rec = mirrorByMs.get(ms);
      if (!rec || rec.failed) return null;
      return rec;
    } catch (e) { return null; }
  }

  function mirrorBufferedEnd(rec) {
    try {
      var b = rec && rec.mSB && rec.mSB.buffered;
      if (b && b.length) return b.end(b.length - 1);
    } catch (e) {}
    return 0;
  }

  function ensureSilence(v, st) {
    try {
      var AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return false;
      if (!st.ac) {
        st.ac = new AC();
        st.gain = st.ac.createGain();
        st.gain.gain.value = 0;
        st.gain.connect(st.ac.destination);
      }
      if (st.ac.state !== 'running') {
        try { st.ac.resume(); } catch (e) {}
      }
      if (st.ac.state === 'suspended' || st.ac.state === 'closed') return false;
      if (!st.srcNode) {
        st.srcNode = st.ac.createMediaElementSource(v);
        st.srcNode.connect(st.gain);
      }
      try { st.gain.gain.value = 0; } catch (e) {}
      st.silenced = true;
      return true;
    } catch (e) { return false; }
  }

  function restoreOriginalAudio(st) {
    try {
      if (st && st.gain && st.silenced) {
        st.gain.gain.value = 1;
        st.silenced = false;
      }
    } catch (e) {}
  }

  // Spiegel stumm vorwaermen, waehrend das Video noch mit alter Rate laeuft.
  function syncPrepare(v, targetRate) {
    try {
      var st = v.__couchSync;
      var rec = st && st.active ? st.rec : findMirrorForVideo(v);
      if (!rec || rec.failed || !rec.el) return;
      try { rec.el.playbackRate = targetRate; } catch (e) {}
    } catch (e) {}
  }

  // Liefert eine tatsaechlich gepufferte Abspielzeit nahe t (oder null).
  // Kleine Luecken (bis maxGap s) werden uebersprungen, damit der reine
  // Audio-Spiegel nicht an einer Pufferluecke haengen bleibt (ein <video>
  // laeuft dort ueber die Videospur weiter, ein <audio> nicht).
  function bufferedRangeFor(el, t, maxGap) {
    try {
      var b = el.buffered;
      if (!b || !b.length) return null;
      var nextStart = null;
      for (var i = 0; i < b.length; i++) {
        var s = b.start(i);
        var e = b.end(i);
        if (t >= s && t <= e - 0.08) return t;
        if (t < s && (nextStart === null || s < nextStart)) nextStart = s;
      }
      if (nextStart !== null && nextStart - t <= (maxGap || 1.5)) {
        return nextStart + 0.04;
      }
      return null;
    } catch (e) { return null; }
  }

  // Gibt t zurueck, wenn t sicher in einem gepufferten Bereich liegt, sonst null.
  function bufferedExact(el, t) {
    try {
      var b = el.buffered;
      if (!b) return null;
      for (var i = 0; i < b.length; i++) {
        if (t >= b.start(i) + 0.02 && t <= b.end(i) - 0.12) return t;
      }
    } catch (e) {}
    return null;
  }

  // Originalton wieder hoerbar machen, Spiegel stumm/pausiert lassen.
  function setFallback(st, v) {
    try {
      if (!st || st.fallback) return;
      st.fallback = true;
      st.fbArmed = false;
      st.errAvg = null;
      st.lastVT = undefined;
      st.lastAT = undefined;
      restoreOriginalAudio(st);
      var a = st.rec && st.rec.el;
      if (a) {
        try { a.muted = true; } catch (e) {}
        try { a.pause(); } catch (e) {}
      }
    } catch (e) {}
  }

  // Spiegel wieder an die richtige Stelle setzen und stumm vorlaufen lassen.
  // Im naechsten Tick wird uebernommen, sobald er stabil spielt.
  function armFallbackRecovery(st, v, desired, rate) {
    try {
      var a = st.rec.el;
      var t = bufferedExact(a, desired + rate * 0.32);
      if (t === null) t = bufferedExact(a, desired);
      if (t === null) { st.fbArmed = false; return; }
      a.muted = true;
      try { a.pause(); } catch (e) {}
      if (a.playbackRate !== rate) a.playbackRate = rate;
      a.currentTime = t;
      var p = a.play();
      if (p && p.catch) p.catch(function () {});
      st.fbArmed = true;
      st.lastSeek = Date.now();
      st.lastVT = v.currentTime;
      st.lastAT = a.currentTime;
    } catch (e) {
      st.fbArmed = false;
    }
  }

  function syncActivate(v, rate) {
    try {
      if (v.__couchSync && v.__couchSync.active) { syncAdjust(v, false); return true; }
      if (v.mediaKeys || v.webkitKeys) return false;
      var rec = findMirrorForVideo(v);
      if (!rec || rec.failed || !rec.mSrc || rec.mSrc.readyState === 'closed') return false;
      var desiredRate = rate || v.playbackRate || 1;
      if (desiredRate < MIN_RATE) return false;
      var offset = desiredRate * syncLatency;
      var desired = v.currentTime + offset;
      var target = bufferedExact(rec.el, desired + desiredRate * 0.32);
      if (target === null) target = bufferedExact(rec.el, desired);
      if (target === null) target = bufferedRangeFor(rec.el, desired, 1.0);
      if (target === null) return false;
      var st = v.__couchSync || { active: false };
      v.__couchSync = st;
      if (!ensureSilence(v, st)) return false;
      st.rec = rec;
      st.offset = offset;
      st.rate = desiredRate;
      st.errAvg = null;
      st.lastSeek = Date.now();
      st.fallback = false;
      st.fbArmed = false;
      st.lastVT = undefined;
      st.lastAT = undefined;
      st.active = true;
      var a = rec.el;
      try {
        try { a.pause(); } catch (e) {}
        a.preservesPitch = v.preservesPitch;
        a.volume = v.volume;
        a.muted = v.muted;
        a.playbackRate = desiredRate;
        a.currentTime = target;
      } catch (e) {}
      try {
        var p = a.play();
        if (p && p.catch) p.catch(function () {});
      } catch (e) {}
      return true;
    } catch (e) { return false; }
  }

  function syncAdjust(v, userSeek) {
    try {
      var st = v.__couchSync;
      if (!st || !st.active || !st.rec) return;
      var a = st.rec.el;
      var rate = v.playbackRate || 1;
      if (rate < MIN_RATE) {
        try { a.pause(); a.muted = true; } catch (e) {}
        st.active = false;
        restoreOriginalAudio(st);
        return;
      }
      var offset = rate * syncLatency;
      var rateChanged = st.rate !== rate;
      st.rate = rate;
      st.offset = offset;
      try { a.preservesPitch = v.preservesPitch; a.volume = v.volume; } catch (e) {}
      if (v.paused || v.ended || v.seeking) {
        try { a.pause(); } catch (e) {}
        st.lastVT = undefined;
        st.lastAT = undefined;
        return;
      }
      if (!st.fallback) {
        try { a.muted = v.muted; } catch (e) {}
      }
      if (rateChanged || userSeek) { st.errAvg = null; st.lastVT = undefined; st.lastAT = undefined; }
      if (userSeek) {
        // Waehrend/Nach dem Spulen erst Originalton, der Spiegel wird im
        // naechsten Tick gepuffert und sauber nachgefuehrt (keine Aussetzer).
        setFallback(st, v);
        return;
      }
      if (!st.fallback && a.paused) {
        if (v.readyState < 3) return;
        var desired = v.currentTime + offset;
        var target = bufferedExact(a, desired + rate * 0.32);
        if (target === null) target = bufferedExact(a, desired);
        if (target === null) target = bufferedRangeFor(a, desired, 1.0);
        if (target !== null) {
          try {
            if (Math.abs(a.currentTime - target) > 0.02) a.currentTime = target;
          } catch (e) {}
          try {
            var p = a.play();
            if (p && p.catch) p.catch(function () {});
          } catch (e) {}
          st.errAvg = null;
          st.lastSeek = Date.now();
          st.lastVT = undefined;
          st.lastAT = undefined;
        } else {
          setFallback(st, v);
        }
      }
    } catch (e) {}
  }

  function syncTick() {
    try {
      var vids = document.querySelectorAll('video');
      var now = Date.now();
      for (var i = 0; i < vids.length; i++) {
        var v = vids[i];
        if (isKick(v)) continue;
        var st = v.__couchSync;
        if (st && st.active && st.rec) {
          var a = st.rec.el;
          if (st.rec.failed) {
            try { a.pause(); } catch (e) {}
            st.active = false;
            restoreOriginalAudio(st);
            continue;
          }
          if (v.paused || v.ended || v.seeking) {
            if (!a.paused) { try { a.pause(); } catch (e) {} }
            if (st.fbArmed) {
              st.fbArmed = false;
              try { a.muted = true; } catch (e) {}
            }
            st.lastVT = undefined;
            st.lastAT = undefined;
            continue;
          }
          var rate = v.playbackRate || 1;
          if (rate < MIN_RATE) {
            try { a.pause(); a.muted = true; } catch (e) {}
            st.active = false;
            restoreOriginalAudio(st);
            continue;
          }
          if (v.readyState < 3) {
            // Video puffert selbst: Spiegel anhalten, bis das Video wieder laeuft.
            if (!a.paused) { try { a.pause(); } catch (e) {} }
            if (st.fbArmed) {
              st.fbArmed = false;
              try { a.muted = true; } catch (e) {}
            }
            st.lastVT = undefined;
            st.lastAT = undefined;
            continue;
          }
          var offset = rate * syncLatency;
          st.rate = rate;
          st.offset = offset;
          var desired = v.currentTime + offset;
          var target = bufferedRangeFor(a, desired, 1.5);

          if (st.fallback) {
            var exactDesired = bufferedExact(a, desired);
            if (target === null || exactDesired === null) {
              if (st.fbArmed) {
                try { a.pause(); a.muted = true; } catch (e) {}
                st.fbArmed = false;
              }
              st.lastVT = v.currentTime;
              st.lastAT = a.currentTime;
              continue;
            }
            if (!st.fbArmed) {
              armFallbackRecovery(st, v, desired, rate);
              continue;
            }
            try { if (a.playbackRate !== rate) a.playbackRate = rate; } catch (e) {}
            var fbErr = desired - a.currentTime;
            if (fbErr > 1.0 && now - (st.lastSeek || 0) > 500) {
              // Ziel weit weggelaufen (z. B. Pufferluecke): neu ansetzen.
              st.lastSeek = now;
              armFallbackRecovery(st, v, desired, rate);
              continue;
            }
            if (a.seeking) continue;
            if (a.paused) {
              if (now - (st.lastSeek || 0) > 700) {
                st.lastSeek = now;
                armFallbackRecovery(st, v, desired, rate);
              }
              continue;
            }
            if (a.readyState < 3) continue;
            if (Math.abs(fbErr) > 0.3) {
              // Der Spiegel laeuft noch stumm: mit Startvorlauf ausrichten
              // (hoechstens einmal pro Sekunde, damit kein Seek-Dauerschleifen
              // entsteht). Erst danach wird er hoerbar uebernommen.
              if (now - (st.lastSeek || 0) > 1000) {
                var corr = bufferedExact(a, desired + (fbErr > 0 ? rate * 0.32 : 0));
                if (corr === null) corr = exactDesired;
                st.lastSeek = now;
                try { a.currentTime = corr; } catch (e) {}
              }
              continue;
            }
            if (ensureSilence(v, st)) {
              try {
                a.muted = v.muted;
                a.volume = v.volume;
                if (a.playbackRate !== rate) a.playbackRate = rate;
              } catch (e) {}
              st.fallback = false;
              st.fbArmed = false;
              st.errAvg = null;
              st.lastSeek = now;
              st.lastVT = v.currentTime;
              st.lastAT = a.currentTime;
            } else {
              try { a.pause(); a.muted = true; } catch (e) {}
              st.fbArmed = false;
            }
            continue;
          }

          // Aktiver Spiegelbetrieb: Haengt der Spiegel (Pufferluecke, Unterbrechung)
          // oder ist die Zielstelle nicht gepuffert, sofort auf Originalton wechseln.
          var vAdv = st.lastVT === undefined ? 0 : v.currentTime - st.lastVT;
          var aAdv = st.lastAT === undefined ? 0 : a.currentTime - st.lastAT;
          var stalled = (st.lastVT !== undefined && vAdv > 0.08 && aAdv < 0.02);
          st.lastVT = v.currentTime;
          st.lastAT = a.currentTime;

          if (target === null || stalled) {
            setFallback(st, v);
            continue;
          }

          if (a.paused) {
            try {
              var runT = bufferedExact(a, desired + rate * 0.32);
              if (runT === null) runT = bufferedExact(a, desired);
              if (runT === null) runT = target;
              if (Math.abs(a.currentTime - runT) > 0.05) a.currentTime = runT;
              if (a.playbackRate !== rate) a.playbackRate = rate;
              var p = a.play();
              if (p && p.catch) p.catch(function () {});
            } catch (e) {}
            st.errAvg = null;
            st.lastSeek = now;
            st.lastVT = undefined;
            st.lastAT = undefined;
            continue;
          }

          var err = desired - a.currentTime;
          if (Math.abs(err) > 0.6 && now - (st.lastSeek || 0) > 1200) {
            // Grosse Abweichung: einmalig springen, mit Startvorlauf wie beim
            // Aktivieren, damit der Sprung nicht sofort wieder hinterherhaengt.
            var seekT = bufferedExact(a, desired + (err > 0 ? rate * 0.32 : 0));
            if (seekT === null) seekT = bufferedExact(a, desired);
            if (seekT === null) seekT = target;
            st.lastSeek = now;
            st.errAvg = null;
            try {
              a.currentTime = seekT;
              if (a.playbackRate !== rate) a.playbackRate = rate;
            } catch (e) {}
            st.lastVT = undefined;
            st.lastAT = undefined;
            continue;
          }
          if (a.readyState < 3) {
            // Daten knapp: nicht regeln; naechster Tick prueft auf Haenger.
            continue;
          }
          if (st.errAvg === null || st.errAvg === undefined) st.errAvg = err;
          else st.errAvg = st.errAvg * 0.7 + err * 0.3;
          var want = rate;
          if (Math.abs(st.errAvg) > 0.05) {
            // Sanfte, pitch-neutrale Regelung (max. +-3,5 %).
            var extra = st.errAvg / (Math.max(rate, 0.5) * 3.5);
            extra = Math.max(-0.035, Math.min(0.035, extra));
            want = rate * (1 + extra);
          }
          try {
            if (Math.abs(a.playbackRate - want) > 0.003) a.playbackRate = want;
          } catch (e) {}
        } else {
          // Stumm mitlaufenden Spiegel vorwaermen/synchron halten.
          var rec = findMirrorForVideo(v);
          if (rec && !rec.failed && rec.el && !v.paused && !v.ended && v.readyState >= 2) {
            var m = rec.el;
            var vrate = v.playbackRate || 1;
            try { if (m.muted !== true) m.muted = true; } catch (e) {}
            try { if (m.playbackRate !== vrate) m.playbackRate = vrate; } catch (e) {}
            if (m.paused) {
              if (mirrorBufferedEnd(rec) > v.currentTime + 0.5) {
                try { m.currentTime = Math.max(0, v.currentTime); } catch (e) {}
                try {
                  var mp = m.play();
                  if (mp && mp.catch) mp.catch(function () {});
                } catch (e) {}
              }
            } else if (Math.abs(m.currentTime - v.currentTime) > 2.0) {
              try { m.currentTime = v.currentTime; } catch (e) {}
            }
            // Schnelle Wiedergabe ohne aktiven Sync (z. B. weil das Spiegelziel
            // beim Umschalten noch nicht gepuffert war): regelmaessig neu versuchen.
            if (isFast(v) && v.readyState >= 3) {
              if (!v.__couchActRetry || now - v.__couchActRetry >= 700) {
                v.__couchActRetry = now;
                syncActivate(v, v.playbackRate);
              }
            }
          }
        }
      }
    } catch (e) {}
  }

  // =====================================================================================
  // Frame-Kick
  // =====================================================================================
  function cleanupKick(t) {
    if (!t || t.__couchCleaned) return;
    t.__couchCleaned = true;
    try { t.pause(); } catch (e) {}
    try { t.removeAttribute('src'); t.load(); } catch (e) {}
    try { if (t.parentNode) t.parentNode.removeChild(t); } catch (e) {}
    if (active === t) active = null;
    samples = (typeof WeakMap === 'function') ? new WeakMap() : null;
  }

  function startKick(force, origin) {
    try {
      if (active) return false;
      var now = Date.now();
      if (now - lastKick < (force ? 1000 : 3500)) return false;
      var originPlaying = false;
      try {
        originPlaying = !!(origin && origin.tagName === 'VIDEO' && !isKick(origin) &&
          !origin.paused && !origin.ended);
      } catch (e) {}
      if (!originPlaying && !anyFastPlaying()) return false;
      var parent = document.body || document.documentElement;
      if (!parent) return false;
      lastKick = now;
      var t = document.createElement('video');
      t.id = KICK_ID;
      t.muted = true;
      t.defaultMuted = true;
      t.playsInline = true;
      t.preload = 'auto';
      t.tabIndex = -1;
      t.setAttribute('muted', '');
      t.setAttribute('playsinline', '');
      t.setAttribute('aria-hidden', 'true');
      t.setAttribute('data-tv-boost', '1');
      try { t.disablePictureInPicture = true; } catch (e) {}
      try { t.disableRemotePlayback = true; } catch (e) {}
      t.style.cssText = 'position:fixed;left:0;top:0;width:8px;height:8px;margin:0;padding:0;' +
        'border:0;border-radius:0;background:#000;opacity:1;pointer-events:none;z-index:2147483647;';
      t.addEventListener('ended', function () { cleanupKick(t); });
      t.addEventListener('error', function () { cleanupKick(t); });
      active = t;
      parent.appendChild(t);
      t.src = 'data:video/mp4;base64,' + B64;
      try {
        var p = t.play();
        if (p && p.catch) p.catch(function () { cleanupKick(t); });
      } catch (e) { cleanupKick(t); return false; }
      setTimeout(function () { cleanupKick(t); }, 3000);
      return true;
    } catch (e) {
      return false;
    }
  }

  function applyNativeRate(v, val) {
    try { if (rateDesc && rateDesc.set) rateDesc.set.call(v, val); } catch (e) {}
  }

  function flushPendingRate() {
    var p = pendingRate;
    if (!p) return;
    pendingRate = null;
    try { clearTimeout(p.timer); } catch (e) {}
    try { clearTimeout(p.timer2); } catch (e) {}
    if (p.kick && p.onPlaying) {
      try { p.kick.removeEventListener('playing', p.onPlaying); } catch (e) {}
    }
    if (!p.done) {
      p.done = true;
      applyNativeRate(p.v, p.val);
    }
  }

  function setPlaybackRate(v, val) {
    var num = Number(val);
    if (!rateDesc || !rateDesc.set) return;
    if (pendingRate && pendingRate.v !== v) flushPendingRate();
    if (pendingRate) {
      flushPendingRate();
    }
    var needsKick = false;
    try {
      needsKick = !isKick(v) && v && v.tagName === 'VIDEO' && num >= MIN_RATE &&
        !v.paused && !v.ended && v.readyState >= 2 && v.playbackRate < MIN_RATE;
    } catch (e) {}
    if (needsKick) {
      // Spiegel schon waehrend des Kicks stumm auf die Zielrate umstellen.
      syncPrepare(v, num);
    }
    if (!needsKick || !startKick(true, v)) {
      applyNativeRate(v, val);
      return;
    }
    var entry = { v: v, val: val, done: false, kick: active, onPlaying: null, timer: 0, timer2: 0 };
    pendingRate = entry;
    var finish = function () {
      if (entry.done) return;
      entry.done = true;
      if (pendingRate === entry) pendingRate = null;
      try { clearTimeout(entry.timer); } catch (e) {}
      try { clearTimeout(entry.timer2); } catch (e) {}
      if (entry.kick && entry.onPlaying) {
        try { entry.kick.removeEventListener('playing', entry.onPlaying); } catch (e) {}
      }
      applyNativeRate(v, entry.val);
    };
    if (entry.kick) {
      entry.onPlaying = function () {
        if (entry.done || entry.timer2) return;
        entry.timer2 = setTimeout(finish, 300);
      };
      try { entry.kick.addEventListener('playing', entry.onPlaying); } catch (e) {}
    }
    entry.timer = setTimeout(finish, 700);
  }

  try {
    rateDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'playbackRate');
    if (rateDesc && rateDesc.set && rateDesc.get && rateDesc.configurable) {
      Object.defineProperty(HTMLMediaElement.prototype, 'playbackRate', {
        configurable: true,
        enumerable: rateDesc.enumerable,
        get: rateDesc.get,
        set: function (val) { setPlaybackRate(this, val); }
      });
    } else {
      rateDesc = null;
    }
  } catch (e) { rateDesc = null; }

  function sampleBad(v) {
    if (!samples || !v.getVideoPlaybackQuality) return false;
    if (v.paused || v.ended || v.readyState < 2) { samples.delete(v); return false; }
    var q;
    try { q = v.getVideoPlaybackQuality(); } catch (e) { return false; }
    var now = Date.now();
    var p = samples.get(v);
    samples.set(v, { t: now, f: q.totalVideoFrames, d: q.droppedVideoFrames });
    if (!p) return false;
    var dt = now - p.t;
    var df = q.totalVideoFrames - p.f;
    var dd = q.droppedVideoFrames - p.d;
    if (dt < 1200 || df < 16) return false;
    return (dd / df) > 0.15;
  }

  function tick() {
    try {
      var vids = document.querySelectorAll('video');
      for (var i = 0; i < vids.length; i++) {
        var v = vids[i];
        if (!isFast(v) || v.paused || v.ended) { if (samples) samples.delete(v); continue; }
        if (sampleBad(v)) {
          if (samples) samples.delete(v);
          if (retryKicks < 2 && startKick(false)) retryKicks++;
        }
      }
    } catch (e) {}
  }

  function onMediaEvent(e) {
    try {
      var v = e && e.target;
      if (!v || v.tagName !== 'VIDEO' || isKick(v)) return;
      var t = e.type;
      if (t === 'ratechange') {
        retryKicks = 0;
        if (samples) samples.delete(v);
        if (isFast(v) && !v.paused && !v.ended) {
          if (!(v.__couchSync && v.__couchSync.active)) syncActivate(v, v.playbackRate);
          else syncAdjust(v, false);
          startKick(true);
        } else if (v.__couchSync && v.__couchSync.active) {
          syncAdjust(v, false);
        } else {
          var rec0 = findMirrorForVideo(v);
          if (rec0 && rec0.el) { try { rec0.el.playbackRate = v.playbackRate; } catch (e) {} }
        }
      } else if (t === 'playing') {
        retryKicks = 0;
        if (samples) samples.delete(v);
        if (v.__couchSync && v.__couchSync.active) {
          syncAdjust(v, false);
          if (v.__couchSync.rec && !v.__couchSync.fallback) {
            try {
              var p = v.__couchSync.rec.el.play();
              if (p && p.catch) p.catch(function () {});
            } catch (e) {}
          }
        } else if (isFast(v) && v.readyState >= 2) {
          syncActivate(v, v.playbackRate);
          startKick(true);
        }
      } else if (v.__couchSync && v.__couchSync.active) {
        if (t === 'pause' || t === 'ended' || t === 'waiting' || t === 'seeking') {
          try { v.__couchSync.rec.el.pause(); } catch (e) {}
          if (v.__couchSync.fbArmed) {
            v.__couchSync.fbArmed = false;
            try { v.__couchSync.rec.el.muted = true; } catch (e) {}
          }
          if (t === 'seeking') setFallback(v.__couchSync, v);
        } else if (t === 'seeked') {
          syncAdjust(v, true);
        } else if (t === 'play') {
          syncAdjust(v, false);
        } else if (t === 'volumechange') {
          try {
            var a = v.__couchSync.rec.el;
            a.volume = v.volume;
            if (!v.__couchSync.fallback) a.muted = v.muted;
          } catch (e) {}
        }
      }
      if (t === 'loadstart' || t === 'emptied') {
        if (v.__couchSync) {
          try { v.__couchSync.rec.el.pause(); } catch (e) {}
          v.__couchSync.active = false;
          restoreOriginalAudio(v.__couchSync);
        }
      }
    } catch (e) {}
  }

  try {
    document.addEventListener('ratechange', onMediaEvent, true);
    document.addEventListener('playing', onMediaEvent, true);
    document.addEventListener('pause', onMediaEvent, true);
    document.addEventListener('play', onMediaEvent, true);
    document.addEventListener('ended', onMediaEvent, true);
    document.addEventListener('waiting', onMediaEvent, true);
    document.addEventListener('seeking', onMediaEvent, true);
    document.addEventListener('seeked', onMediaEvent, true);
    document.addEventListener('volumechange', onMediaEvent, true);
    document.addEventListener('loadstart', onMediaEvent, true);
    document.addEventListener('emptied', onMediaEvent, true);
    setInterval(tick, 1500);
    setInterval(syncTick, 400);
  } catch (e) {}
})();
"""
}
