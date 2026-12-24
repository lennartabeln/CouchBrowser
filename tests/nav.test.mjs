import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { JSDOM } from 'jsdom';

const source = fs.readFileSync(new URL('../app/src/main/java/de/couchbrowser/tv/NavScript.kt', import.meta.url), 'utf8');
const part1 = source.match(/private const val JS_PART1 = """([\s\S]*?)"""\n\n    private const val JS_PART2/)?.[1];
const part2 = source.match(/private const val JS_PART2 = """([\s\S]*?)"""\n\n    val JS/)?.[1];
assert.ok(part1 && part2, 'could not extract NavScript JS');
const NAV_JS = part1 + part2;

function createEnv(bodyHtml) {
  const dom = new JSDOM(`<!doctype html><html><head></head><body>${bodyHtml}</body></html>`, {
    url: 'https://example.test/',
    runScripts: 'dangerously',
    pretendToBeVisual: true
  });
  const { window } = dom;
  window.innerWidth = 960;
  window.innerHeight = 540;
  window.scrollTo = () => {};
  window.scrollBy = () => {};
  window.Element.prototype.getBoundingClientRect = function () {
    const r = this.__rect;
    if (!r) return { left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0, x: 0, y: 0 };
    return {
      left: r.left, top: r.top, right: r.left + r.width, bottom: r.top + r.height,
      width: r.width, height: r.height, x: r.left, y: r.top
    };
  };
  window.eval(NAV_JS);
  return window;
}

function setRect(window, selector, left, top, width, height) {
  const el = window.document.querySelector(selector);
  assert.ok(el, `missing fixture element ${selector}`);
  el.__rect = { left, top, width, height };
  return el;
}

test('hidden ancestors are filtered but visible elements inside stale aria-hidden panels remain reachable', () => {
  const window = createEnv(`
    <div style="display:none"><button class="dh">Hidden display</button></div>
    <div style="visibility:hidden"><button class="vh">Hidden visibility</button></div>
    <div style="opacity:0"><button class="oh">Hidden opacity</button></div>
    <div aria-hidden="true"><button class="av">Aria only</button></div>
    <button class="vis">Visible</button>
  `);
  try {
    setRect(window, '.dh', 20, 20, 120, 40);
    setRect(window, '.vh', 20, 80, 120, 40);
    setRect(window, '.oh', 20, 140, 120, 40);
    setRect(window, '.av', 20, 200, 120, 40);
    setRect(window, '.vis', 20, 260, 120, 40);
    const candidates = window.__tvNav._debug().candidates;
    assert.ok(candidates.some(c => c.startsWith('BUTTON.vis@')), 'visible button missing');
    assert.ok(candidates.some(c => c.startsWith('BUTTON.av@')), 'visible child of stale aria-hidden panel missing');
    assert.ok(!candidates.some(c => c.startsWith('BUTTON.dh@')), 'display:none ancestor leaked');
    assert.ok(!candidates.some(c => c.startsWith('BUTTON.vh@')), 'visibility:hidden ancestor leaked');
    assert.ok(!candidates.some(c => c.startsWith('BUTTON.oh@')), 'opacity:0 ancestor leaked');
  } finally {
    window.close();
  }
});

test('Down enters an open header dropdown and moves between its entries', () => {
  const window = createEnv(`
    <header>
      <button class="account">Account</button>
      <div aria-hidden="true" class="dropdown" style="position:absolute">
        <a class="help" href="#help">Hilfe</a>
        <a class="login" href="#login">Anmelden</a>
      </div>
    </header>
    <main>
      <a class="watch" href="#watch">Jetzt ansehen</a>
    </main>
  `);
  try {
    setRect(window, '.account', 876, 11, 40, 38);
    setRect(window, '.help', 802, 138, 114, 38);
    setRect(window, '.login', 802, 182, 114, 38);
    setRect(window, '.watch', 72, 276, 139, 60);
    const nav = window.__tvNav;
    nav.setMode('direct', false);
    for (let i = 0; i < 6 && !nav._debug().current?.includes('account'); i++) nav.moveTab(1);
    assert.match(nav._debug().current, /account/);
    nav.move(0, 1);
    assert.match(nav._debug().current, /help/);
    nav.move(0, 1);
    assert.match(nav._debug().current, /login/);
    nav.move(0, -1);
    assert.match(nav._debug().current, /help/);
  } finally {
    window.close();
  }
});

test('Right at the last visible carousel card keeps focus in the row', () => {
  const window = createEnv(`
    <div class="carousel" style="overflow:hidden; width:600px">
      <div class="swiper-slide" data-swiper-slide-index="0">
        <a class="card1" href="#card1">Card 1</a>
      </div>
      <div class="swiper-slide" data-swiper-slide-index="1">
        <a class="card2" href="#card2">Card 2</a>
      </div>
    </div>
    <a class="outside" href="#outside">Outside</a>
  `);
  try {
    setRect(window, '.carousel', 20, 100, 600, 200);
    const slide1 = setRect(window, '.swiper-slide:nth-child(1)', 20, 100, 280, 200);
    const slide2 = setRect(window, '.swiper-slide:nth-child(2)', 320, 100, 280, 200);
    setRect(window, '.card1', 40, 120, 240, 160);
    setRect(window, '.card2', 340, 120, 240, 160);
    setRect(window, '.outside', 700, 140, 150, 80);
    const carousel = window.document.querySelector('.carousel');
    const sw = {
      params: { loop: true, slidesPerGroup: 1, a11y: {} },
      slides: [slide1, slide2],
      activeIndex: 0,
      realIndex: 0,
      slideToLoop(index) { this.activeIndex = index; this.realIndex = index; },
      slidePrev() {},
      slideNext() {}
    };
    carousel.swiper = sw;
    const nav = window.__tvNav;
    nav.setMode('direct', false);
    for (let i = 0; i < 10 && !nav._debug().current?.includes('card1'); i++) nav.moveTab(1);
    assert.match(nav._debug().current, /card1/);
    nav.move(1, 0);
    assert.match(nav._debug().current, /card2/);
    nav.move(1, 0);
    assert.match(nav._debug().current, /card2/);
    assert.equal(sw.activeIndex, 1, 'carousel must not loop past the real last card');
  } finally {
    window.close();
  }
});

test('startup direct focus blurs an input so the keyboard does not open', () => {
  const window = createEnv(`
    <form>
      <input id="q" data-tv-first-focus="1">
      <button class="open" type="submit">Open</button>
    </form>
  `);
  try {
    setRect(window, '#q', 20, 20, 300, 52);
    setRect(window, '.open', 340, 20, 100, 52);
    const input = window.document.getElementById('q');
    input.focus();
    assert.equal(window.document.activeElement, input);
    window.__tvNav.setMode('direct', true);
    assert.notEqual(window.document.activeElement, input);
    assert.equal(window.document.querySelector('.__tv_focus_ring')?.id, 'q');
  } finally {
    window.close();
  }
});
