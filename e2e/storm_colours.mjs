// Plays a storm of four colours in a browser with a pretend gamepad, on a
// clock run faster than life: picks two bolts before each stage, takes
// power-ups and reads what the storm turned into. Needs a running server and a
// built UI. Usage:
//   BASE_URL=http://127.0.0.1:8080 SHOTS=shots node e2e/storm_colours.mjs
import assert from 'node:assert/strict';
import { mkdirSync } from 'node:fs';
import { chromium } from 'playwright-core';

const base = process.env.BASE_URL ?? 'http://127.0.0.1:8080';
const dir = process.env.SHOTS ?? 'shots';
mkdirSync(dir, { recursive: true });
const ok = (what) => console.log(`ok - ${what}`);
const hues = ['amber', 'blue', 'pink', 'green'];
const button = { green: 0, pink: 1, blue: 2, amber: 3 };

const browser = await chromium.launch({ channel: 'chrome' });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  await page.addInitScript(() => {
    window.pad = { connected: true, mapping: 'standard', axes: [0, 0, 0, 0], buttons: Array.from({ length: 17 }, () => ({ pressed: false, value: 0 })) };
    navigator.getGamepads = () => [window.pad];
    // the same storm every time
    let s = 12345;
    Math.random = () => { s = (s * 16807) % 2147483647; return s / 2147483647; };
  });
  await page.clock.install();
  await page.goto(`${base}/ui/index.html?view=storm`);
  await page.getByTestId('storm-go').waitFor();
  await page.clock.runFor(500);
  const debug = () => page.evaluate(() => gensymbiosis.ui.storm.debug());
  const pad = (axes, held = []) => page.evaluate(([axes, held]) => {
    window.pad.axes = axes; window.pad.buttons.forEach((b, i) => { b.pressed = held.includes(i); b.value = b.pressed ? 1 : 0; });
  }, [axes, held]);
  const press = async (b) => { await pad([0, 0, 0, 0], [b]); await page.clock.runFor(100); await pad([0, 0, 0, 0]); await page.clock.runFor(150); };

  await page.screenshot({ path: `${dir}/colours-ready.png` });
  await press(2);
  let g = await debug();
  assert.equal(g.phase, 'loading');
  await page.getByTestId('storm-loadout').waitFor();
  ok('X on the pad starts a storm of four colours, with bolts to pick');

  await press(7);
  assert.equal((await debug()).phase, 'loading');
  await press(button.blue);
  await press(button.blue);
  await press(button.pink);
  await press(7);
  assert.equal((await debug()).phase, 'loading');
  ok("it doesn't begin with fewer than two");
  await page.clock.runFor(4000);
  await page.getByTestId('storm-pick-green').click();
  await page.clock.runFor(200);
  await page.screenshot({ path: `${dir}/colours-pick.png` });
  await press(6);
  g = await debug();
  assert.equal(g.phase, 'playing');
  assert.deepEqual(g.carry, ['pink', 'green']);
  await pad([0, 0, 1, 0], [6]);
  await page.clock.runFor(400);
  assert.equal((await debug()).loaded, 'green');
  await pad([0, 0, 1, 0], [7]);
  await page.clock.runFor(400);
  assert.equal((await debug()).loaded, 'pink');
  ok('each trigger fires the bolt picked for it');

  // let go until a power shot is ready
  await pad([0, 0, 1, 0]);
  for (let i = 0; i < 90 && !(await page.locator('.storm-bar .over.ready').count()); i++) await page.clock.runFor(100);
  await page.clock.runFor(100);
  await page.screenshot({ path: `${dir}/colours-power-ready.png` });
  await pad([0, 0, 1, 0], [7]);
  await page.clock.runFor(130);
  await page.screenshot({ path: `${dir}/colours-power-shot.png` });
  assert.equal((await debug())['power-shots'], 1);
  ok('a full meter left alone gives one power shot');

  // keep away from what's close, and fire at the nearest crowd with the bolt
  // that matches what's in the way, if it's carried
  const wrap = (d) => d - Math.round(d);
  let seen;
  const fly = async (shot) => {
    for (let i = 0; i < 1000; i++) {
      g = await debug();
      if (g.phase !== 'playing') return;
      const at = g.xs.map((x, k) => [wrap(x - g.ship.x), wrap(g.ys[k] - g.ship.y), hues[g.types[k]]]).map(([x, y, h]) => [Math.hypot(x, y), x, y, h]);
      const hunters = g.hunters.map((h) => [wrap(h.x - g.ship.x), wrap(h.y - g.ship.y)]).map(([x, y]) => [Math.hypot(x, y), x, y]);
      const by = (a, b) => a[0] - b[0];
      const crowd = at.filter(([, x, y]) => at.filter(([, u, v]) => Math.hypot(x - u, y - v) < 0.06).length > 6);
      const target = hunters.sort(by)[0] ?? crowd.sort(by)[0];
      const [mx, my] = [...at.filter(([d]) => d < 0.13), ...hunters.filter(([d]) => d < 0.25)]
        .reduce(([a, b], [d, x, y]) => [a - x / Math.max(d, 0.02) ** 2, b - y / Math.max(d, 0.02) ** 2], [0, 0]);
      const m = Math.hypot(mx, my) || 1;
      const move = mx || my ? [mx / m, my / m] : target && target[0] > 0.35 ? [0.7 * target[1] / target[0], 0.7 * target[2] / target[0]] : [0, 0];
      let left = false;
      if (target) {
        const [cx, cy] = [target[1] / target[0], target[2] / target[0]];
        const first = at.filter(([, x, y]) => x * cx + y * cy > 0 && Math.abs(x * cy - y * cx) < 0.02).sort(by)[0];
        left = first?.[3] === g.carry[1];
      }
      await pad([...move, ...(target ? [target[1] / target[0], target[2] / target[0]] : [0, 0])], target && target[0] < 0.4 && (g.charge > 15.5 ? Boolean(await page.locator('.storm-bar .over.ready').count()) : g.charge > 6) ? [left ? 6 : 7] : []);
      await page.clock.runFor(120);
      if (g.bonus && g.bonus.at !== seen) { seen = g.bonus.at; await page.screenshot({ path: `${dir}/colours-bonus.png` }); }
      if (shot && g.clock > (g.stage === 1 ? 4 : 22)) { await page.screenshot({ path: `${dir}/${shot}.png` }); shot = null; }
    }
  };
  let cleared = 0;
  for (const stage of [1, 2, 3]) {
    await fly(`colours-${stage}`);
    await pad([0, 0, 0, 0]);
    await page.clock.runFor(300);
    if (g.phase === 'over') break;
    assert.equal(g.stage, stage);
    await press(1);
    const after = await debug();
    assert.equal(after.phase, 'loading');
    assert.equal(after.stage, stage + 1);
    const now = after.census.at(-1).worn;
    const [a, b] = [...hues].sort((x, y) => now[y] - now[x]);
    await press(button[a]);
    await press(button[b]);
    await page.clock.runFor(4000);
    await press(7);
    const next = await debug();
    assert.equal(next.phase, 'playing');
    assert.deepEqual(next.carry, [a, b]);
    cleared++;
  }
  assert.ok(cleared >= 1);
  ok(`${cleared} stages cleared, with new bolts picked after each`);

  await press(0);
  assert.equal((await debug()).phase, 'over');
  await page.getByTestId('storm-bands').waitFor();
  await page.screenshot({ path: `${dir}/colours-over.png` });
  const kept = await page.evaluate(() => JSON.parse(localStorage.getItem('gensymbiosis-storm-runs')));
  assert.equal(kept.length, 1);
  assert.equal(kept[0].mode, 'colours');
  assert.ok(kept[0].census.length > 3);
  console.log(`score ${kept[0].score}, ${JSON.stringify(kept[0]).length} bytes kept, ${kept[0]['one-shots'] ?? 0} one-shots of ${kept[0].power}, ${kept[0].reactions ?? 0} chain reactions, bolts ${JSON.stringify(kept[0].record.map((r) => r.shots))}`);
  ok('what the storm turned into is shown and the run is kept');
  assert.deepEqual(errors, []);
  ok('no errors on the page');
} finally {
  await browser.close();
}
