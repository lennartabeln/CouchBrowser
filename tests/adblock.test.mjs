import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { JSDOM } from 'jsdom';

const runtime = fs.readFileSync(
  new URL('../app/src/main/assets/adblock_runtime.js', import.meta.url),
  'utf8'
);

function createEnv(bodyHtml, url = 'https://example.test/page') {
  const dom = new JSDOM(
    `<!doctype html><html><head></head><body>${bodyHtml}</body></html>`,
    { url, runScripts: 'dangerously', pretendToBeVisual: true }
  );
  const { window } = dom;
  window.eval(runtime);
  return window;
}

function wait(ms = 40) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function rulesText(window) {
  const style = window.document.getElementById('__couch_adblock_style');
  if (!style || !style.sheet) return '';
  return Array.from(style.sheet.cssRules).map((rule) => rule.cssText).join('\n');
}

test('applies hide selectors and procedural actions', async () => {
  const window = createEnv(`
    <div class="ad-banner">Banner</div>
    <div class="card"><div class="promo">Sponsored card</div></div>
    <div class="sponsored" style="color: red">Styled</div>
    <div class="overlay">Overlay</div>
  `);
  try {
    window.couchAdblockRuntime(
      {
        hide: ['.ad-banner'],
        exceptions: [],
        procedural: [
          {
            selector: [
              { type: 'css-selector', arg: '.promo' },
              { type: 'has-text', arg: 'Sponsored' },
              { type: 'upward', arg: '1' }
            ],
            action: { type: 'remove' }
          },
          {
            selector: [{ type: 'css-selector', arg: '.sponsored' }],
            action: { type: 'style', arg: 'display: none !important' }
          },
          {
            selector: [{ type: 'css-selector', arg: '.overlay' }],
            action: { type: 'remove' }
          }
        ],
        injected_script: '',
        generichide: true
      },
      null
    );
    await wait();

    assert.match(rulesText(window), /\.ad-banner\s*\{\s*display: none !important/);
    assert.equal(window.document.querySelector('.card'), null);
    assert.equal(window.document.querySelector('.overlay'), null);
    assert.match(window.document.querySelector('.sponsored').style.cssText, /display:\s*none/);
  } finally {
    window.close();
  }
});

test('queries generic class/id rules lazily through the bridge', async () => {
  const window = createEnv(`
    <div class="generic-ad">Ad</div>
    <div class="allowed generic-ad">Allowed</div>
    <div id="sponsored-box">Box</div>
  `);
  try {
    const calls = [];
    window.couchAdblockRuntime(
      {
        hide: [],
        exceptions: ['.allowed'],
        procedural: [],
        injected_script: '',
        generichide: false
      },
      (classesJson, idsJson, exceptionsJson) => {
        const classes = JSON.parse(classesJson);
        const ids = JSON.parse(idsJson);
        const exceptions = JSON.parse(exceptionsJson);
        calls.push({ classes, ids, exceptions });
        const selectors = [];
        if (classes.includes('generic-ad') && !exceptions.includes('.generic-ad')) {
          selectors.push('.generic-ad');
        }
        if (ids.includes('sponsored-box')) selectors.push('#sponsored-box');
        return JSON.stringify(selectors);
      }
    );
    await wait();

    assert.ok(calls.length > 0);
    const allClasses = new Set(calls.flatMap((call) => call.classes));
    const allIds = new Set(calls.flatMap((call) => call.ids));
    assert.ok(allClasses.has('generic-ad'));
    assert.ok(allIds.has('sponsored-box'));
    assert.ok(calls.every((call) => call.exceptions.includes('.allowed')));
    const css = rulesText(window);
    assert.match(css, /\.generic-ad/);
    assert.match(css, /#sponsored-box/);
  } finally {
    window.close();
  }
});

test('handles dynamic nodes and skips generic lookups with generichide', async () => {
  const window = createEnv('<div id="root"></div>');
  try {
    let calls = 0;
    window.couchAdblockRuntime(
      {
        hide: ['.dynamic-banner'],
        exceptions: [],
        procedural: [],
        injected_script: '',
        generichide: true
      },
      () => {
        calls++;
        return '[]';
      }
    );
    const banner = window.document.createElement('div');
    banner.className = 'dynamic-banner';
    window.document.getElementById('root').appendChild(banner);
    await wait();
    assert.equal(calls, 0);
    assert.equal(window.getComputedStyle(banner).display, 'none');
  } finally {
    window.close();
  }
});
