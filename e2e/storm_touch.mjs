// Plays a little of a storm of four colours with two fingers, on a tablet
// and a phone: aims without firing while the bolts refill, snipes, and swaps
// bolts without letting go of the ship. Needs a running server and a built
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

  // eased back and pushed straight out: the other bolt, with both thumbs down
  await page.clock.runFor(500);
  const first = (await debug()).loaded;
  await drag(2, right[0], right[1] - 48);
  await drag(2, right[0], right[1] - 95);
  g = await debug();
  assert.notEqual(g.loaded, first, 'the pump swaps bolts');
  assert.ok(Math.abs(g.ship.heading + Math.PI / 2) < 0.05, 'aiming the same way');
  await drag(2, right[0], right[1] - 48);
  await page.clock.runFor(600);
  await drag(2, right[0], right[1] - 95);
  assert.notEqual((await debug()).loaded, first, 'the slow one does not');
  ok('a quick pump swaps bolts with neither thumb lifted, and a slow one does not');
  await lift(2);

  // the round button, while the other thumb flies
  const b = await page.getByTestId('storm-thumb-swap').boundingBox();
  assert.ok(b.x >= 0 && b.y >= 0 && b.x + b.width <= viewport.width && b.y + b.height <= viewport.height, 'it is on the screen');
  const [bx, by] = [b.x + b.width / 2, b.y + b.height / 2];
  const was = (await debug()).loaded;
  await put(2, bx, by);
  assert.notEqual((await debug()).loaded, was, 'the button swaps bolts');
  await drag(2, bx - 30, by);
  await page.clock.runFor(500);
  g = await debug();
  assert.ok(Math.abs(Math.abs(g.ship.heading) - Math.PI) < 0.05, 'the same thumb aims');
  assert.notEqual(g.loaded, was);
  await lift(2);
  await put(2, bx, by);
  await lift(2);
  assert.equal((await debug()).loaded, was);
  assert.ok((await page.locator('.storm-stick.fly').count()) === 1, 'the left thumb never let go');
  ok('the round button swaps bolts while the other thumb flies, and goes on to aim');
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
