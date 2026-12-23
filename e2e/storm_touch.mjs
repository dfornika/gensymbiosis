// Plays a little of a storm of four colours with two fingers, on a tablet
// and a phone: aims without firing while the bolts refill, snipes, and swings
// round firing to see the bolts match what they hit. Needs a running server and a built
// UI. Usage:
//   BASE_URL=http://127.0.0.1:8080 SHOTS=shots node e2e/storm_touch.mjs
import assert from 'node:assert/strict';
import { mkdirSync } from 'node:fs';
import { chromium } from 'playwright-core';

const base = process.env.BASE_URL ?? 'http://127.0.0.1:8080';
const dir = process.env.SHOTS ?? 'shots';
mkdirSync(dir, { recursive: true });

const screens = {
  tablet: { width: 1180, height: 820 },
  'tablet-upright': { width: 820, height: 1180 },
  // what's left of a phone's screen inside its browser
  phone: { width: 412, height: 722 },
  'phone-sideways': { width: 853, height: 257 },
  // and sideways once the game has filled the screen
  'phone-filled': { width: 900, height: 412 },
};

const play = async (browser, name, viewport) => {
  const ok = (what) => console.log(`ok - ${name}: ${what}`);
  const context = await browser.newContext({ viewport, hasTouch: true, isMobile: true, deviceScaleFactor: 2 });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  await page.addInitScript(() => {
    let s = 12345;
    Math.random = () => { s = (s * 16807) % 2147483647; return s / 2147483647; };
  });
  await page.clock.install();
  await page.goto(`${base}/ui/index.html?view=storm`);
  await page.getByTestId('storm-go').waitFor();
  await page.clock.runFor(500);
  const debug = () => page.evaluate(() => gensymbiosis.ui.storm.debug());
  await page.screenshot({ path: `${dir}/touch-${name}-start.png` });
  // everything on the start screen can be seen, without scrolling where
  // there's room and by scrolling where there isn't
  const cover = await page.getByTestId('storm-cover').evaluate((el) => {
    const box = el.getBoundingClientRect();
    const [first, last] = [el.firstElementChild, el.lastElementChild].map((c) => c.getBoundingClientRect());
    return { above: box.top - first.top, below: last.bottom - box.bottom };
  });
  assert.ok(cover.above <= 0, `the top isn't cut off, by ${cover.above}`);
  assert.ok(cover.below <= 0, `every button shows, short by ${cover.below}`);
  ok('the start screen fits');
  await page.getByRole('button', { name: /^Four colours/ }).tap();
  const filled = await page.evaluate(() => Boolean(document.fullscreenElement));
  assert.equal(filled, name.startsWith('phone-'), 'only a phone on its side fills the screen');
  await page.clock.runFor(300);
  for (const hue of ['amber', 'blue']) { await page.getByTestId(`storm-pick-${hue}`).tap(); await page.clock.runFor(100); }
  await page.screenshot({ path: `${dir}/touch-${name}-pick.png` });
  await page.locator('.storm-cover .storm-go').tap();
  await page.clock.runFor(100);
  assert.equal((await debug()).phase, 'playing');

  const cdp = await context.newCDPSession(page);
  // each says only which finger changed; the others stay as they were. The
  // browser can say it's done before the page has had the touch, so wait
  await page.evaluate(() => {
    window.touches = 0;
    for (const t of ['pointerdown', 'pointermove', 'pointerup']) addEventListener(t, () => { window.touches += 1; });
  });
  const touch = async (type, id, x, y) => {
    const had = await page.evaluate(() => window.touches);
    await cdp.send('Input.dispatchTouchEvent', { type, touchPoints: [{ id, x, y }] });
    for (let i = 0; i < 200 && (await page.evaluate(() => window.touches)) === had; i++) await new Promise((r) => setTimeout(r, 5));
    await page.clock.runFor(40);
  };
  const at = {};
  const put = (id, x, y) => { at[id] = [x, y]; return touch('touchStart', id, x, y); };
  const drag = (id, x, y) => { at[id] = [x, y]; return touch('touchMove', id, x, y); };
  const lift = (id) => touch('touchEnd', id, ...at[id]);
  const left = [viewport.width * 0.2, viewport.height * 0.7];
  const right = [viewport.width * 0.72, viewport.height * 0.7];

  // a short drag aims, and doesn't fire
  await put(1, ...left);
  await drag(1, left[0] + 25, left[1]);
  await put(2, ...right);
  await drag(2, right[0], right[1] - 24);
  await page.clock.runFor(800);
  let g = await debug();
  assert.ok(Math.abs(g.ship.heading + Math.PI / 2) < 0.05, `points up, not ${g.ship.heading}`);
  assert.equal(g.bolts.length, 0);
  ok('a short drag aims without firing');

  // a longer one fires, and easing back refills with the aim kept
  await drag(2, right[0], right[1] - 80);
  await page.clock.runFor(2500);
  const spent = (await debug()).charge;
  await page.screenshot({ path: `${dir}/touch-${name}-firing.png` });
  assert.ok(spent < 14, `firing uses bolts, ${spent} left`);
  await drag(2, right[0], right[1] - 42);
  for (let i = 0; i < 60 && !(await page.locator('.storm-bar .over.ready').count()); i++) await page.clock.runFor(150);
  g = await debug();
  assert.ok(g.charge > spent, 'the meter refills');
  assert.ok(Math.abs(g.ship.heading + Math.PI / 2) < 0.05, 'and the aim is kept');
  assert.equal(await page.locator('.storm-bar .over.ready').count(), 1);
  await page.screenshot({ path: `${dir}/touch-${name}-ready.png` });
  await drag(2, right[0], right[1] - 90);
  await page.clock.runFor(60);
  assert.equal((await debug())['power-shots'], 1);
  ok('easing back refills with the aim kept, and a push fires a power shot');
  await page.screenshot({ path: `${dir}/touch-${name}-power.png` });

  // swung round while firing, with nothing else to press: each bolt matches
  // what it's going to hit
  const before = (await debug()).shots;
  const hits = new Map();
  for (let i = 0; i < 50; i++) {
    const a = i * 0.25;
    await drag(2, right[0] + 60 * Math.sin(a), right[1] - 60 * Math.cos(a));
    // looked at often, so the cell that was hit is still where it was
    for (let j = 0; j < 4; j++) {
      await page.clock.runFor(20);
      const d = await debug();
      for (const h of d.blasts) {
        if (h.kind !== 'soak' || hits.has(`${h.at} ${h.x}`)) continue;
        const near = (k) => Math.hypot(d.xs[k] - h.x, d.ys[k] - h.y);
        const cell = d.xs.reduce((best, _, k) => (near(k) < near(best) ? k : best), 0);
        hits.set(`${h.at} ${h.x}`, { matched: h.in > 1, could: d.types[cell] < 2 });
      }
    }
  }
  g = await debug();
  assert.ok(g.shots.amber > (before.amber ?? 0) && g.shots.blue > (before.blue ?? 0), 'both bolts are used');
  // amber and blue are the first two types; nothing matches the others
  const could = [...hits.values()].filter((h) => h.could);
  const matched = could.filter((h) => h.matched).length;
  assert.ok(could.length > 4 && matched / could.length > 0.65, `${matched} of ${could.length} hits that could match did`);
  assert.equal(await page.locator('.storm-stick').count(), 2, 'neither thumb let go');
  assert.equal(await page.locator('.storm-swap:visible').count(), 0, 'nothing to press');
  ok(`bolts match what they hit by themselves (${matched} of the ${could.length} hits that could, of ${hits.size})`);
  assert.deepEqual(errors, []);
  await context.close();
};

const browser = await chromium.launch({ channel: 'chrome' });
try {
  const done = await Promise.allSettled(Object.entries(screens).map(([name, v]) => play(browser, name, v)));
  done.forEach((d, i) => { if (d.status === 'rejected') console.error(`not ok - ${Object.keys(screens)[i]}:`, d.reason); });
  process.exitCode = done.some((d) => d.status === 'rejected') ? 1 : 0;
} finally {
  await browser.close();
}
