// Plays a storm in stages in a browser with a pretend gamepad, on a clock
// run faster than life: takes a power-up, finishes, and reads the family
// tree. Needs a running server and a built UI. Usage:
//   BASE_URL=http://127.0.0.1:8080 SHOTS=shots node e2e/storm_stages.mjs
import assert from 'node:assert/strict';
import { mkdirSync } from 'node:fs';
import { chromium } from 'playwright-core';

const base = process.env.BASE_URL ?? 'http://127.0.0.1:8080';
const dir = process.env.SHOTS ?? 'shots';
mkdirSync(dir, { recursive: true });
const ok = (what) => console.log(`ok - ${what}`);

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

  await page.screenshot({ path: `${dir}/stages-ready.png` });
  await press(1);
  let g = await debug();
  assert.equal(g.phase, 'playing');
  assert.equal(g.stage, 1);
  ok('B on the pad starts a storm in stages');

  await pad([0, 0, 1, 0], [6]);
  await page.clock.runFor(400);
  g = await debug();
  assert.equal(g.loaded, 'blue');
  assert.ok(g.shots.blue > 0 && !g.shots.amber);
  await pad([0, 0, 1, 0], [7]);
  await page.clock.runFor(400);
  assert.equal((await debug()).loaded, 'amber');
  ok('the left trigger fires blue and the right one amber');

  // back away from what's close and fire the matching bolt at the nearest crowd, until
  // the stage or the ship is done
  const wrap = (d) => d - Math.round(d);
  const sides = (id) => {
    const cs = g.coats.filter((_, k) => g.packs[k] === id);
    return Math.min(cs.filter((c) => c > 0.12).length, cs.filter((c) => c < -0.12).length) >= 0.3 * cs.length;
  };
  const fly = async (shot) => {
    for (let i = 0; i < 1000; i++) {
      g = await debug();
      if (g.phase !== 'playing') return;
      const at = g.xs.map((x, k) => [wrap(x - g.ship.x), wrap(g.ys[k] - g.ship.y)]).map(([x, y]) => [Math.hypot(x, y), x, y]);
      const hunters = g.hunters.map((h) => [wrap(h.x - g.ship.x), wrap(h.y - g.ship.y)]).map(([x, y]) => [Math.hypot(x, y), x, y]);
      const by = (a, b) => a[0] - b[0];
      const crowd = at.filter(([, x, y]) => at.filter(([, u, v]) => Math.hypot(x - u, y - v) < 0.06).length > 6);
      const target = hunters.sort(by)[0] ?? crowd.sort(by)[0];
      const [mx, my] = [...at.filter(([d]) => d < 0.13), ...hunters.filter(([d]) => d < 0.25)]
        .reduce(([a, b], [d, x, y]) => [a - x / Math.max(d, 0.02) ** 2, b - y / Math.max(d, 0.02) ** 2], [0, 0]);
      const m = Math.hypot(mx, my) || 1;
      const move = mx || my ? [mx / m, my / m] : target && target[0] > 0.35 ? [0.7 * target[1] / target[0], 0.7 * target[2] / target[0]] : [0, 0];
      // the coat of the cells by the target, which is the bolt they call for
      const coat = target ? at.reduce((sum, [, x, y], k) => sum + (Math.hypot(x - target[1], y - target[2]) < 0.05 ? g.coats[k] : 0), 0) : 0;
      await pad([...move, ...(target ? [target[1] / target[0], target[2] / target[0]] : [0, 0])], target && target[0] < 0.4 ? [coat < 0 ? 6 : 7] : []);
      await page.clock.runFor(120);
      if (shot && g.clock > 15 && g.hunters.some((h) => h.mood === 'stalk' && sides(h.id))) { await page.screenshot({ path: `${dir}/${shot}.png` }); shot = null; }
    }
  };
  let cleared = 0;
  for (const stage of [1, 2, 3]) {
    await fly(`stages-${stage}`);
    await pad([0, 0, 0, 0]);
    await page.clock.runFor(300);
    if (g.phase === 'over') break;
    assert.equal(g.stage, stage);
    await page.screenshot({ path: `${dir}/stages-choice-${stage}.png` });
    await press(0);
    assert.equal((await debug()).phase, 'between');
    await press(stage === 1 ? 2 : 1);
    const after = await debug();
    assert.equal(after.phase, 'playing');
    assert.equal(after.stage, stage + 1);
    assert.equal(after.taken[stage - 1], g.offer[stage === 1 ? 0 : 1]);
    cleared++;
  }
  assert.ok(cleared >= 1);
  ok(`${cleared} power-ups taken with X and B, and A doesn't take one by accident`);

  await press(0);
  assert.equal((await debug()).phase, 'over');
  await page.getByTestId('storm-tree').waitFor();
  await page.screenshot({ path: `${dir}/stages-over.png` });
  const kept = await page.evaluate(() => JSON.parse(localStorage.getItem('gensymbiosis-storm-runs')));
  assert.equal(kept.length, 1);
  assert.ok(kept[0].strains.length >= 3 && kept[0].census.length > 3);
  console.log(`score ${kept[0].score}, ${kept[0].strains.length} strains, ${JSON.stringify(kept[0]).length} bytes kept`);
  ok('the family tree is shown and the run is kept');
  assert.deepEqual(errors, []);
  ok('no errors on the page');
} finally {
  await browser.close();
}
