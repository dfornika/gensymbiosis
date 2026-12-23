// Screenshots of the canvas page, for looking at it without a browser (CI
// keeps them as an artifact). Needs a running server with evolution on and
// a built UI. Usage:
//   BASE_URL=http://127.0.0.1:8080 TOKEN=dev-token SHOTS=shots node e2e/shots.mjs
// Leaves the canvas showing home, as it found it.
import { mkdirSync } from 'node:fs';
import { chromium } from 'playwright-core';

// Click a robot on the canvas from inside the page, in one go: robots
// walk, so read where they are and press at once, and only where the
// canvas itself is on top (the panels cover parts of it). Returns how
// many robots were in view and whether one could be pressed.
const pressRobot = (page, i) => page.evaluate((i) => {
  const canvas = document.querySelector('[data-testid="stage"] canvas');
  if (!canvas) return { robots: 0, pressed: false };
  const r = canvas.getBoundingClientRect();
  const robots = gensymbiosis.ui.page.stage.debug().screen.robots;
  const open = robots.map(([x, y]) => [r.left + x * r.width, r.top + y * r.height])
    .filter(([cx, cy]) => document.elementFromPoint(cx, cy) === canvas);
  if (open.length === 0) return { robots: robots.length, pressed: false };
  const [cx, cy] = open[i % open.length];
  const ev = (type, buttons) => new PointerEvent(type, { bubbles: true, cancelable: true, composed: true,
    clientX: cx, clientY: cy, pointerId: 1, pointerType: 'mouse', isPrimary: true, button: 0, buttons });
  canvas.dispatchEvent(ev('pointerdown', 1));
  canvas.dispatchEvent(ev('pointerup', 0));
  return { robots: robots.length, pressed: true };
}, i);

const base = process.env.BASE_URL ?? 'http://127.0.0.1:8080';
const token = process.env.TOKEN ?? 'dev-token';
const dir = process.env.SHOTS ?? 'shots';
mkdirSync(dir, { recursive: true });

const browser = await chromium.launch({ channel: 'chrome' });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  page.on('console', (m) => { if (/^lab:/.test(m.text())) console.log(`page says: ${m.text()}`); });
  const shot = async (name, what) => {
    await page.screenshot({ path: `${dir}/${name}.png` });
    console.log(`shot - ${name}: ${what}`);
  };
  const envMap = page.getByRole('group', { name: 'Environments map' });
  // Worlds are picked on the Galaxy screen.
  const pick = async (id) => {
    await page.getByRole('tab', { name: 'Galaxy' }).click();
    await envMap.locator(`[data-env="${id}"]`).click();
  };
  const toCanvas = () => page.getByRole('tab', { name: 'Canvas' }).click();

  await page.goto(`${base}/ui/`);
  try {
    await page.getByTestId('side-picker').waitFor({ timeout: 15000 });
    await page.waitForTimeout(1500);
    await shot('00-pick-a-side', 'a new player picks the planet whose robots they command');
    await page.getByTestId('side-picker').locator('[data-env="marsh"]').click();
  } catch (e) {
    console.log(`side picker shot failed: ${e.message.split('\n')[0]}`);
  }
  await page.getByLabel('Token', { exact: true }).fill(token);
  await page.getByRole('status', { name: 'Token status' }).getByText(/accepted/).waitFor({ timeout: 15000 });
  await page.getByRole('tab', { name: 'Canvas' }).click();
  await page.getByTestId('link').getByText(/linked/).waitFor({ timeout: 15000 });
  await page.getByTestId('environment-now').waitFor({ timeout: 15000 });

  // Let the worlds run a while, so the charts and the canvas have something on them.
  await page.waitForTimeout(25000);
  await shot('01-canvas-home', 'the canvas on home, with the Environments panel');
  // Your own planet: no fog there.
  const lookAt = async (env) => {
    await page.locator(`[data-testid="look-at"][data-env="${env}"]`).click({ timeout: 5000 });
    await page.waitForFunction(`gensymbiosis.ui.page.stage.debug().env === ${JSON.stringify(env)}`, null, { timeout: 30000 }).catch(() => {});
    await page.waitForTimeout(1500);
  };
  await lookAt('marsh');
  await shot('01h-own-planet', 'your own planet (Marsh), with no fog: robots in their faction colours, gates and builds');
  await lookAt('canyon');
  await shot('01p-canyon', 'the fourth planet (Canyon, a placeholder name), seen as a rival through fog');
  // The Command Deck: give it to Marsh (this page's side), as if Marsh had
  // taken it, and see the news, the chip and a rival planet with no fog.
  const evalCode = async (code) => {
    const r = await fetch(`${base}/api/eval`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', accept: 'application/json', authorization: `Bearer ${token}` },
      body: JSON.stringify({ code }),
    });
    console.log(`eval ${code.slice(0, 60)}: ${(await r.text()).slice(0, 160)}`);
  };
  try {
    await evalCode('(deck-times! {"dunes" 1310 "marsh" 724 "canyon" 95})');
    await evalCode('(hold-deck! "marsh")');
    await page.getByTestId('deck-chip').waitFor({ timeout: 10000 }).catch(() => {});
    await page.waitForTimeout(1200);
    await shot('18-deck-held', 'Marsh holds the Command Deck: the chip with today\'s times held, and the news');
    console.log(`board: ${await page.getByTestId('deck-board').first().innerText().catch(() => 'none')}`);
    console.log(`strip: ${(await page.locator('.world-switch button').allInnerTexts().catch(() => [])).map(t => t.replace(/\s+/g, ' ')).join(' | ')}`);
    await page.locator('.world-switch').screenshot({ path: `${dir}/18e-world-row.png` }).catch(() => {});
    console.log('shot - 18e-world-row: the world buttons: the station in the middle, planets on their gate\'s side, your energy (⚡)');
    await page.waitForTimeout(1500);
    await shot('18a-deck-no-fog', 'holding the deck: Canyon, a rival planet, with no fog');
    await lookAt('home');
    await shot('18b-station-deck', 'the station: four corner gates and the Command Deck in the middle');
    await lookAt('marsh');
    await shot('18c-replicator', 'your planet with its Replicator in the middle');
    await evalCode('(do (in-env! "marsh") (knock-down-replicator!) (in-env! "home"))');
    await page.waitForTimeout(2500);
    await shot('18d-replicator-down', 'its Replicator shot down: rebuilding, no robots made meanwhile');
    try {
      // The rebel gene: write it into some of Marsh's robots, as viruses
      // would, and wake a few: they turn vibrant red and fight where they
      // stand. The Monitor's marsh card and the Lab show the carriers.
      await evalCode('(do (in-env! "marsh") [(seed-rebel-gene! 0.35) (wake-rebels! 5) (in-env! "home")])');
      await page.waitForTimeout(3000);
      await shot('20-rebels-marsh', 'Marsh with five of its robots woken as rebels (vibrant red), fighting where they stand');
    } catch (e) { console.log(`rebel shots failed: ${e.message.split('\n')[0]}`); }
    await evalCode('(hold-deck! nil)');
  } catch (e) {
    console.log(`deck shots: ${e.message}`);
  }
  try {
    // A player's agent drives three robots (done here through the admin
    // playground; a real agent uses the pilot tools over MCP).
    const r = await fetch(`${base}/api/eval`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', accept: 'application/json', authorization: `Bearer ${token}` },
      body: JSON.stringify({ code: '(do (in-env! "marsh") (let [ids (drive! "marsh" 3 "Dan")] (in-env! "home") ids))' }),
    });
    console.log(`driving: ${(await r.text()).slice(0, 200)}`);
    await page.waitForTimeout(2500);
    // Close in on the first driven robot the page knows of.
    await page.waitForFunction('gensymbiosis.ui.page.stage.debug().piloted.length > 0', null, { timeout: 10000 }).catch(() => {});
    const seen = await page.evaluate(() => {
      const d = gensymbiosis.ui.page.stage.debug();
      return { piloted: d.piloted, pilots: d.pilots };
    });
    console.log(`driven robots on the page: ${JSON.stringify(seen)}`);
    if (seen.piloted.length > 0) {
      const [, fx, fy] = seen.piloted[0];
      await page.evaluate(([x, y]) => gensymbiosis.ui.page.stage.focus(x, y, 2.5), [fx, fy]);
      await page.waitForTimeout(800);
    }
    await shot('01i-piloted', 'robots a player\'s agent drives: outlined, named, with a trail');
    const sb = await page.getByTestId('stage').boundingBox();
    await page.mouse.move(sb.x + sb.width / 2, sb.y + sb.height / 2);
    await page.mouse.wheel(0, 1400);
    await page.waitForTimeout(1200);
    await shot('01j-piloted-dots', 'zoomed out: driven robots keep a marker on their dot');
    await page.getByTestId('stage').dblclick();
    await page.waitForTimeout(300);
  } catch (e) {
    console.log(`pilot shots failed: ${e.message.split('\n')[0]}`);
  }
  try {
    // Your robots may be off screen for a moment: try for a while.
    for (let i = 0; i < 15; i++) {
      await page.getByTestId('squad-pick').click();
      if (await page.getByTestId('squad-count').isVisible()) break;
      await page.waitForTimeout(1000);
    }
    await page.getByTestId('squad-count').waitFor({ timeout: 3000 });
    await page.locator('[data-mode="swarm"]').click();
    await page.waitForTimeout(2500);
    await shot('01f-squad-orders', 'your robots picked (yellow rings), told to swarm');
    await page.getByTestId('squad-free').click();
  } catch (e) {
    console.log(`squad shot failed: ${e.message.split('\n')[0]}`);
  }
  try {
    // Building draws on the side's store, which fills slowly by itself:
    // fill it, as if Marsh's players had spun their flywheels.
    await evalCode('(do (in-env! "marsh") (fill-battery!) (in-env! "home"))');
    await page.waitForTimeout(1500);
    await page.getByTestId('build-open').click();
    await page.getByTestId('build-energy').waitFor({ timeout: 3000 });
    // Tap open ground with the turret picked, then a wall beside it.
    const tap = async (fx, fy) => page.evaluate(([fx, fy]) => {
      const canvas = document.querySelector('[data-testid="stage"] canvas');
      const r = canvas.getBoundingClientRect();
      const x = r.left + r.width * fx, y = r.top + r.height * fy;
      const ev = (type, buttons) => new PointerEvent(type, { clientX: x, clientY: y, bubbles: true, cancelable: true,
        composed: true, pointerId: 7, pointerType: 'mouse', isPrimary: true, button: 0, buttons });
      canvas.dispatchEvent(ev('pointerdown', 1));
      canvas.dispatchEvent(ev('pointerup', 0));
    }, [fx, fy]);
    // Open ground on the floor, away from the gates and robots.
    const floor = await page.evaluate(() => gensymbiosis.ui.page.stage.debug().screen.floor);
    const near = (a, b) => Math.hypot(a[0] - b[0], a[1] - b[1]) < 0.12;
    const spot = floor.find((p) => floor.some((q) => q !== p && Math.abs(q[1] - p[1]) < 0.01 && q[0] > p[0] && near(p, q))) || floor[0] || [0.3, 0.6];
    const beside = floor.find((q) => q !== spot && Math.abs(q[1] - spot[1]) < 0.01 && q[0] > spot[0] && near(spot, q)) || [spot[0] + 0.05, spot[1]];
    await tap(spot[0], spot[1]);
    await page.waitForTimeout(800);
    console.log(`turret at ${spot}: ${await page.getByTestId('build-said').textContent().catch(() => '?')}`);
    await page.locator('[data-tool="wall"]').click();
    await tap(beside[0], beside[1]);
    await page.waitForTimeout(1500);
    console.log(`wall at ${beside}: ${await page.getByTestId('build-said').textContent().catch(() => '?')}`);
    console.log(`builds and gates on the page: ${await page.evaluate(() => { const d = gensymbiosis.ui.page.stage.debug(); return [d.builds, d.gates]; })}`);
    await shot('01g-building', 'building a turret and a wall on your own world');
    await page.locator('[data-tool="power"]').click();
    await page.waitForTimeout(600);
    console.log(`charge gate: ${await page.getByTestId('build-said').textContent().catch(() => '?')}`);
    await shot('01l-charge-gate', '"Charge gate" picked: how long each of your gates stays open on its charge');
    await page.getByTestId('build-energy').click();
    await page.waitForTimeout(400);
    await shot('01m-energy-tip', 'tapping the energy number: how energy works');
    await page.getByTestId('build-energy').click();
    await page.getByTestId('build-done').click();
  } catch (e) {
    console.log(`build shot failed: ${e.message.split('\n')[0]}`);
  }
  try {
    // A new gate from your planet to a rival's (Build > Gate), then a raid
    // through it. The store is filled first, so there's energy to build.
    const tapAt = async (fx, fy) => page.evaluate(([fx, fy]) => {
      const canvas = document.querySelector('[data-testid="stage"] canvas');
      const r = canvas.getBoundingClientRect();
      const x = r.left + r.width * fx, y = r.top + r.height * fy;
      const ev = (type, buttons) => new PointerEvent(type, { clientX: x, clientY: y, bubbles: true, cancelable: true,
        composed: true, pointerId: 8, pointerType: 'mouse', isPrimary: true, button: 0, buttons });
      canvas.dispatchEvent(ev('pointerdown', 1));
      canvas.dispatchEvent(ev('pointerup', 0));
    }, [fx, fy]);
    await evalCode('(do (in-env! "marsh") (fill-battery!) (in-env! "home"))');
    await page.waitForTimeout(1500);
    await page.getByTestId('build-open').click();
    await page.locator('[data-tool="gate"]').click();
    await page.waitForTimeout(500);
    await shot('19-gate-pick', 'Build, Gate: pick the rival planet your new gate goes to');
    await page.locator('[data-testid="gate-to"][data-to="canyon"]').click();
    console.log(`new gate, picked: ${await page.getByTestId('build-said').textContent().catch(() => '?')}`);
    // Tap a spot in the world (not on the screen), so where it lands
    // doesn't hang on how the view is panned.
    const [gx, gy] = await page.evaluate(() => gensymbiosis.ui.page.stage.screen_of(0.34, 0.68));
    await tapAt(gx, gy);
    for (let i = 0; i < 5; i++) {
      await page.waitForTimeout(500);
      console.log(`new gate, ${(i + 1) * 0.5}s: ${await page.getByTestId('build-said').textContent().catch(() => '?')}`);
    }
    await page.getByTestId('build-done').click();
    await shot('19a-gate-placed', 'your new gate to Canyon, where you put it: its ring in Canyon\'s colour');
    try {
      // Drag the new gate's end somewhere else.
      const ends = await page.evaluate(() => gensymbiosis.ui.page.stage.debug()['gate-ends']);
      console.log(`gate ends on marsh before the move: ${JSON.stringify(ends)}`);
      const g = ends.find((e) => e[0] === 'g-canyon');
      const [sx, sy] = await page.evaluate(([x, y]) => gensymbiosis.ui.page.stage.screen_of(x, y), [g[1], g[2]]);
      await page.evaluate(([fx, fy, tx, ty]) => {
        const canvas = document.querySelector('[data-testid="stage"] canvas');
        const r = canvas.getBoundingClientRect();
        const ev = (type, fx, fy, buttons) => new PointerEvent(type, { clientX: r.left + r.width * fx, clientY: r.top + r.height * fy,
          bubbles: true, cancelable: true, composed: true, pointerId: 9, pointerType: 'mouse', isPrimary: true, button: 0, buttons });
        canvas.dispatchEvent(ev('pointerdown', fx, fy, 1));
        for (let i = 1; i <= 8; i++) canvas.dispatchEvent(ev('pointermove', fx + (tx - fx) * i / 8, fy + (ty - fy) * i / 8, 1));
        canvas.dispatchEvent(ev('pointerup', tx, ty, 0));
      }, [sx, sy, sx + 0.12, sy - 0.12]);
      await page.waitForTimeout(800);
      console.log(`gate move: ${await page.getByTestId('gate-said').textContent().catch(() => 'no word')}`);
      await page.waitForTimeout(1500);
      console.log(`gate ends on marsh after the move: ${JSON.stringify(await page.evaluate(() => gensymbiosis.ui.page.stage.debug()['gate-ends']))}`);
      await shot('19f-gate-moved', 'the gate to Canyon dragged up and to the right, for 10 energy');
    } catch (e) {
      console.log(`gate move failed: ${e.message.split('\n')[0]}`);
    }
    await lookAt('canyon');
    await shot('19b-gate-far-end', 'on Canyon: the far end of your new gate, on its edge');
    await lookAt('marsh');
    for (let i = 0; i < 15; i++) {
      await page.getByTestId('squad-pick').click();
      if (await page.getByTestId('squad-count').isVisible()) break;
      await page.waitForTimeout(1000);
    }
    await page.getByTestId('squad-raid').click();
    await page.waitForTimeout(400);
    await shot('19c-raid-pick', 'Raid: pick the gate your picked robots go through');
    const marshOn = async (env) => {
      const envs = await (await fetch(`${base}/api/environments`, { headers: { accept: 'application/json' } })).json();
      const e = envs.environments.find((x) => x.id === env);
      return e?.census?.factions?.marsh ?? 0;
    };
    const sent = Number((await page.getByTestId('squad-count').textContent()).split(' ')[0]);
    await page.locator('[data-testid="raid-to"][data-to="canyon"]').click();
    for (const s of [4, 8, 12]) {
      await page.waitForTimeout(4000);
      console.log(`raid: ${await marshOn('canyon')} Marsh robots on Canyon ${s}s after sending ${sent}`);
    }
    await lookAt('canyon');
    await page.waitForTimeout(3000);
    await shot('19d-raiders', 'on Canyon: your raiders come out of the gate and hunt; the far end of your gate reads Home');
    try {
      for (let i = 0; i < 10; i++) {
        await page.getByTestId('squad-pick').click();
        if (await page.getByTestId('squad-count').isVisible()) break;
        await page.waitForTimeout(800);
      }
      await shot('19e-home-button', 'on Canyon, your raiders picked: Home marches them back through your gate');
      const before = await marshOn('canyon');
      await page.getByTestId('squad-home').click();
      await page.waitForTimeout(10000);
      console.log(`home: ${before} Marsh robots on Canyon, ${await marshOn('canyon')} ten seconds after Home`);
    } catch (e) {
      console.log(`home shot failed: ${e.message.split('\n')[0]}`);
    }
    await lookAt('marsh');
  } catch (e) {
    console.log(`gate and raid shots failed: ${e.message.split('\n')[0]}`);
  }
  try {
    // A gate pair close up: your gate's home end beside the far end of
    // the neighbour's gate to you.
    const ends = await page.evaluate(() => gensymbiosis.ui.page.stage.debug()['gate-ends']);
    console.log(`gate ends on marsh: ${JSON.stringify(ends)}`);
    const far = ends.find((e) => e[0].startsWith('f-')) || ends[0];
    if (far) {
      await page.evaluate(([x, y]) => gensymbiosis.ui.page.stage.focus(x, y, 1.6), [far[1], far[2]]);
      await page.waitForTimeout(1200);
      await shot('01n-gate-pair', 'a gate pair: your own gate (ringed in the colour of where it leads, your arrow out and its name) and a rival\'s gate (red brackets and its owner\'s name)');
      await page.evaluate(([x, y]) => gensymbiosis.ui.page.stage.focus(x, y, 0.6), [far[1], far[2]]);
      await page.waitForTimeout(1200);
      await shot('01o-gate-marks-out', 'zoomed out: the gate marks still say whose gate is whose');
      await page.getByTestId('stage').dblclick();
      await page.waitForTimeout(300);
    }
  } catch (e) {
    console.log(`gate pair shot failed: ${e.message.split('\n')[0]}`);
  }
  try {
    // The flywheel: a flick round it, then the mouse wheel.
    await page.getByTestId('squad-bar').getByTestId('flywheel-open').click();
    const wheel = page.getByTestId('flywheel-wheel');
    await wheel.waitFor({ timeout: 5000 });
    const b = await wheel.boundingBox();
    const cx = b.x + b.width / 2, cy = b.y + b.height / 2, r = b.width * 0.35;
    await page.mouse.move(cx + r, cy);
    await page.mouse.down();
    for (let i = 1; i <= 24; i++) {
      const a = (i * Math.PI) / 6;
      await page.mouse.move(cx + r * Math.cos(a), cy + r * Math.sin(a));
      await page.waitForTimeout(16);
    }
    await page.mouse.up();
    await page.waitForTimeout(300);
    console.log(`flywheel speed after a flick: ${await wheel.getAttribute('data-speed')} rad/s`);
    await shot('17-flywheel-spinning', 'the flywheel just after a flick, still turning: energy a second in the hub');
    for (let i = 0; i < 12; i++) { await page.mouse.wheel(0, 150); await page.waitForTimeout(40); }
    await page.waitForTimeout(5000);
    console.log(`flywheel: ${await page.getByTestId('flywheel-battery').textContent()}, ${await page.getByTestId('flywheel-given').textContent()}`);
    await shot('17a-flywheel-battery', 'the flywheel after some spinning: the store, what you gave of your share, and the store over time');
    await page.getByTestId('flywheel').screenshot({ path: `${dir}/17b-flywheel-close.png` });
    console.log('shot - 17b-flywheel-close: the flywheel card close up');
    await page.getByTestId('flywheel-close').click();
  } catch (e) {
    console.log(`flywheel shots failed: ${e.message.split('\n')[0]}`);
  }
  await lookAt('home');
  await page.screenshot({ path: `${dir}/01b-canvas-home-close.png`, clip: { x: 240, y: 160, width: 480, height: 300 } });
  console.log('shot - 01b-canvas-home-close: a close look at the home station');
  await page.waitForTimeout(4000);
  await shot('01k-station-hallways', 'the station at the starting zoom: robots keep to the rooms and corridors, counts on the world buttons');
  // Zoomed in on the fighting, then out to the dots.
  try {
    const sb = await page.getByTestId('stage').boundingBox();
    await page.mouse.move(sb.x + sb.width / 2, sb.y + sb.height / 2);
    await page.mouse.wheel(0, -700);
    await page.waitForTimeout(1200);
    await shot('01c-battle-zoomed-in', 'zoomed in on the station: robots, lasers, wrecks');
    await page.mouse.wheel(0, 1400);
    await page.waitForTimeout(1200);
    await shot('01d-battle-zoomed-out', 'zoomed out: robots as dots in their factions\' colours');
    await page.getByTestId('stage').dblclick();
    await page.waitForTimeout(300);
  } catch (e) {
    console.log(`zoom shots failed: ${e.message.split('\n')[0]}`);
  }
  // The Tactical look: the same battle as a display, zoomed in and out,
  // and the same scene in pixels; then how long a frame takes with about
  // 500 robots on show, in each look.
  try {
    const sb = await page.getByTestId('stage').boundingBox();
    const tactical = page.getByTestId('tactical');
    // Clicking the button moves the mouse off the canvas, so each zoom
    // goes back to the middle of it first.
    const wheel = async (dy) => {
      await page.mouse.move(sb.x + sb.width / 2, sb.y + sb.height / 2);
      await page.mouse.wheel(0, dy);
    };
    // The grid at a spread of zooms, where it used to shimmer into a plaid.
    for (const z of [0.25, 0.4, 0.6, 1, 1.7, 3]) {
      await page.evaluate((z) => gensymbiosis.ui.page.stage.focus(0.5, 0.5, z), z);
      await page.waitForTimeout(700);
      const at = await page.evaluate(() => gensymbiosis.ui.page.stage.debug().zoom);
      await shot(`16g-grid-zoom-${String(z).replace('.', '')}`, `the Tactical grid at zoom ${at.toFixed(2)}: one-pixel lines, never closer than 12 pixels, no plaid`);
    }
    await wheel(-700);
    await page.waitForTimeout(1200);
    await shot('16-tactical-in', 'the Tactical look (the default), zoomed in: each robot the outline of its mecha, in its side\'s colour');
    await tactical.click();
    await page.waitForTimeout(600);
    await shot('16b-pixel-same', 'the same view with Tactical off: the pixel robots, one tap away');
    await tactical.click();
    await wheel(1400);
    await page.waitForTimeout(1200);
    await shot('16a-tactical-out', 'the Tactical look, zoomed out: diamonds in their sides\' colours on a grid');
    const robots = await page.evaluate(() => gensymbiosis.ui.page.stage.debug().robots.length);
    await page.evaluate((n) => gensymbiosis.ui.page.stage.crowd(n), Math.max(0, 500 - robots));
    const timing = async (what) => {
      await page.waitForTimeout(2500);
      const d = await page.evaluate(() => gensymbiosis.ui.page.stage.debug());
      console.log(`frame - ${what}: ${d['tick-ms']} ms to draw a frame, ${d.fps} fps (${robots} robots plus ${Math.max(0, 500 - robots)} copies)`);
    };
    await timing('Tactical, zoomed out');
    await wheel(-1400);
    await timing('Tactical, zoomed in');
    await shot('16c-tactical-crowd', 'the Tactical look with about 500 robots on show, for the frame timing');
    await tactical.click();
    await timing('Pixel, zoomed in');
    await wheel(1400);
    await timing('Pixel, zoomed out');
    await tactical.click();
    await page.evaluate(() => gensymbiosis.ui.page.stage.crowd(0));
    await page.getByTestId('stage').dblclick();
    await page.waitForTimeout(300);
  } catch (e) {
    console.log(`tactical shots failed: ${e.message.split('\n')[0]}`);
  }
  // Mecha portraits side by side: a parent and its child, then others.
  try {
    const html = await page.evaluate(() => gensymbiosis.ui.mecha.lineup('marsh'));
    const sheet = await browser.newPage({ viewport: { width: 1440, height: 640 } });
    await sheet.setContent(html);
    await sheet.waitForTimeout(300);
    await sheet.screenshot({ path: `${dir}/16d-mecha-lineup.png`, fullPage: true });
    console.log('shot - 16d-mecha-lineup: marsh robots as mechas, a parent and its child first');
    await sheet.close();
  } catch (e) {
    console.log(`lineup shot failed: ${e.message.split('\n')[0]}`);
  }

  // Watch another world from this page, with the switcher along the bottom.
  try {
    for (const env of ['marsh', 'dunes']) {
      await page.locator(`[data-testid="look-at"][data-env="${env}"]`).click({ timeout: 5000 });
      await page.waitForTimeout(3000);
      await shot(`01e-watch-${env}`, env === 'marsh' ? 'watching your own planet: no fog' : `watching ${env}, a rival planet, through your fog`);
    }
    await page.locator('[data-testid="look-at"][data-env="home"]').click({ timeout: 5000 });
    await page.waitForTimeout(1500);
  } catch (e) {
    console.log(`world switch shots failed: ${e.message.split('\n')[0]}`);
  }

  // Click a robot on the canvas: its profile card. Robots move, so read
  // where one is and click straight away, a few times if need be.
  try {
    const box = await page.getByTestId('stage').boundingBox();
    const card = page.getByTestId('profile');
    for (let i = 0; i < 60 && !(await card.isVisible()); i++) {
      const { pressed } = await pressRobot(page, i);
      await page.waitForTimeout(pressed ? 150 : 1000);
    }
    await card.waitFor({ timeout: 2000 });
    await card.getByTestId('profile-weapons').waitFor({ timeout: 6000 }).catch(() => {});
    await page.waitForTimeout(300);
    await card.screenshot({ path: `${dir}/12a-robot-profile.png` });
    console.log('shot - 12a-robot-profile: a robot clicked on the canvas, its profile card');
    await card.locator('.profile-mecha').screenshot({ path: `${dir}/16e-mecha-card.png` });
    console.log('shot - 16e-mecha-card: the same robot as a mecha, in its card');
    await card.getByRole('button', { name: 'Rename' }).click();
    await card.getByLabel('New name').fill('Biscuit');
    await card.getByRole('button', { name: 'Save' }).click();
    await card.getByRole('heading', { name: 'Biscuit' }).waitFor({ timeout: 5000 });
    await shot('12b-robot-renamed', 'the same robot renamed Biscuit, on the canvas');
    await card.getByTestId('profile-poke').click();
    await page.waitForTimeout(900);
    await card.screenshot({ path: `${dir}/12c-robot-poked.png` });
    console.log('shot - 12c-robot-poked: poked, it plays its genome with a playhead along its bytes');
    try {
      await card.locator('details summary').click({ timeout: 3000 });
      await page.waitForTimeout(200);
      await card.screenshot({ path: `${dir}/12d-robot-genes.png` });
      console.log('shot - 12d-robot-genes: its genes listed, on or off, and any a virus broke');
    } catch (e) {
      console.log(`gene list shot failed: ${e.message.split('\n')[0]}`);
    }
    await page.keyboard.press('Escape');
    await card.waitFor({ state: 'hidden', timeout: 5000 });
  } catch (e) {
    console.log(`profile shots failed: ${e.message.split('\n')[0]}`);
  }

  // Let marsh's viruses steal CPU (see README, Cycle theft), so the panel shows it.
  try {
    const r = await fetch(`${base}/mcp`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', accept: 'application/json', authorization: `Bearer ${token}` },
      body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call',
                             params: { name: 'life_params', arguments: { env: 'marsh', changes: { 'cycle-theft': 0.5 } } } }),
    });
    console.log(`cycle theft in marsh: ${r.status}`);
  } catch (e) {
    console.log(`cycle theft not set: ${e.message}`);
  }
  await pick('marsh');
  await page.waitForTimeout(1500);
  console.log(`galaxy deck: ${await page.getByTestId('galaxy-deck').innerText().catch(() => 'none')}`);
  await page.getByTestId('galaxy-deck').screenshot({ path: `${dir}/02e-galaxy-deck.png` }).catch(() => {});
  console.log('shot - 02e-galaxy-deck: the Command Deck leaderboard on the Galaxy');
  await shot('02-galaxy-marsh', 'the Galaxy, marsh picked: the map, the charts (the store among them) and marsh in detail');
  await page.locator('.galaxy-top').screenshot({ path: `${dir}/02a-galaxy-top.png` });
  console.log('shot - 02a-galaxy-top: the Galaxy map and its four charts');
  await page.setViewportSize({ width: 390, height: 844 });
  await page.waitForTimeout(800);
  await shot('02d-galaxy-narrow', 'the Galaxy at phone width');
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.waitForTimeout(500);
  try {
    await page.getByRole('button', { name: 'Five futures' }).click();
    await page.getByRole('img', { name: 'Five futures of the share infected' }).or(page.locator('svg[aria-label="Five futures of the share infected"]')).first().waitFor({ timeout: 60000 });
    await page.waitForTimeout(500);
    await shot('02b-futures-marsh', 'five futures of marsh, each with its own luck');
    await page.getByTestId('sweep').getByRole('button', { name: 'Sweep' }).click();
    await page.locator('svg[aria-label="Sweep of contact"]').waitFor({ timeout: 120000 });
    await page.waitForTimeout(300);
    await shot('02c-sweep-marsh', 'marsh swept over contact: where it tips');
  } catch (e) {
    console.log(`futures shot failed: ${e.message.split('\n')[0]}`);
  }

  // Six robots that do the sum the highlands pay for (see README, Sums).
  const abacus = '[(map (+ 5)) (program (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide)) (program (ld food) (add clock) (st m0)) (part :wheel) (receptor 3)]';
  for (let i = 0; i < 6; i++) {
    const r = await fetch(`${base}/api/lab/release`, {
      method: 'POST',
      headers: { 'content-type': 'application/json', accept: 'application/json', authorization: `Bearer ${token}` },
      body: JSON.stringify({ kind: 'host', env: 'highlands', genome: abacus }),
    });
    if (!r.ok) console.log(`release failed: ${r.status} ${await r.text()}`);
  }
  await pick('highlands');
  await page.waitForTimeout(8000);
  await shot('03-galaxy-highlands', 'highlands picked in the Galaxy, with six robots that do sums released there');

  await pick('marsh');
  await page.getByRole('button', { name: 'Show on canvas' }).click();
  await page.locator('[data-testid="canvas-env"][data-env="marsh"]').waitFor({ timeout: 10000 });
  await toCanvas();
  await page.waitForTimeout(15000);
  await shot('04-canvas-marsh', 'the canvas pointed at marsh');
  await page.getByRole('button', { name: 'Environments', exact: true }).click();
  await page.waitForTimeout(500);
  await shot('04a-canvas-marsh-bloom', 'marsh with the panel closed: the green wash is the Lenia bloom its food grows in');
  await page.getByRole('button', { name: 'Environments', exact: true }).click();

  await pick('highlands');
  await page.getByRole('button', { name: 'Show on canvas' }).click();
  await page.locator('[data-testid="canvas-env"][data-env="highlands"]').waitFor({ timeout: 10000 });
  await toCanvas();
  await page.waitForTimeout(8000);
  await page.getByRole('button', { name: 'Environments', exact: true }).click();
  await page.waitForTimeout(500);
  await shot('04b-canvas-highlands', 'the canvas pointed at highlands, panel closed');
  await page.getByRole('button', { name: 'Environments', exact: true }).click();

  await pick('dunes');
  await page.getByRole('button', { name: 'Show on canvas' }).click();
  await page.locator('[data-testid="canvas-env"][data-env="dunes"]').waitFor({ timeout: 10000 });
  await toCanvas();
  await page.waitForTimeout(8000);
  await page.getByRole('button', { name: 'Environments', exact: true }).click();
  await page.waitForTimeout(500);
  await shot('04c-canvas-dunes', 'the canvas pointed at the dunes, the fourth place, panel closed');
  await page.getByRole('button', { name: 'Environments', exact: true }).click();

  await pick('home');
  await page.getByRole('button', { name: 'Show on canvas' }).click();
  await page.locator('[data-testid="canvas-env"][data-env="home"]').waitFor({ timeout: 10000 });

  try {
    // The lab: pull from marsh, take the first robot apart, try it, search.
    await page.getByRole('tab', { name: 'Lab' }).click();
    const envSelect = page.getByLabel('Environment', { exact: true });
    try {
      await envSelect.locator('option[value="marsh"]').waitFor({ state: 'attached', timeout: 30000 });
    } catch (e) {
      // Say what the page had, so a failure here can be read from the log.
      const seen = await page.evaluate(async () => {
        const r = await fetch('/api/environments');
        const t = await r.text();
        return { status: r.status, body: t.slice(0, 300), options: [...document.querySelectorAll('select[aria-label="Environment"] option')].map(o => o.value) };
      });
      console.log('lab environments:', JSON.stringify(seen));
      throw e;
    }
    await envSelect.selectOption('marsh');
    const sample = page.getByRole('list', { name: 'Organisms pulled' });
    await sample.getByRole('button').first().waitFor({ timeout: 15000 });
    await sample.getByRole('button').first().click();
    await page.getByRole('table', { name: 'Genes' }).waitFor({ timeout: 10000 });
    await shot('06-lab-bench', 'the lab: a marsh organism on the bench, its genes annotated');
    try {
      const map = page.getByRole('group', { name: 'Genome map' });
      await map.getByRole('button').first().click();
      await page.getByTestId('gene-detail').waitFor({ timeout: 5000 });
      await page.locator('.genome-rows tbody tr').nth(1).hover();
      await page.waitForTimeout(300);
      await page.locator('.lab-bench').screenshot({ path: `${dir}/06a-lab-genome-map.png` });
      console.log('shot - 06a-lab-genome-map: the genome map, first gene picked, one instruction hovered');
      const step = page.getByRole('button', { name: 'Read one instruction' });
      // Step into the first gene with real proteins: a few instructions past its start.
      for (let i = 0; i < 7; i++) await step.click();
      await page.getByTestId('expression').waitFor({ timeout: 5000 });
      await page.waitForTimeout(200);
      await page.locator('.lab-bench').screenshot({ path: `${dir}/06b-lab-ribosome-step.png` });
      console.log('shot - 06b-lab-ribosome-step: stepping the ribosome; what the gene has built so far');
      await page.getByRole('button', { name: 'Listen' }).click();
      await page.waitForTimeout(2500);
      await page.locator('.lab-bench').screenshot({ path: `${dir}/06c-lab-ribosome-listen.png` });
      console.log('shot - 06c-lab-ribosome-listen: Listen playing, the ribosome following the tune');
      await page.getByRole('button', { name: 'Stop', exact: true }).click();
    } catch (e) {
      console.log(`genome map shot failed: ${e.message.split('\n')[0]}`);
    }
    await page.getByRole('button', { name: 'Try in sandbox' }).click();
    await page.locator('.lab-chart svg').waitFor({ timeout: 20000 });
    await page.getByRole('button', { name: 'Search sample' }).click();
    await page.waitForTimeout(500);
    await shot('07-lab-sandbox-search', 'the lab after a sandbox run and a search of the sample');
    await page.getByLabel('Kind', { exact: true }).selectOption('virus');
    await sample.getByRole('button').first().waitFor({ timeout: 15000 });
    await sample.getByRole('button').first().click();
    await page.getByRole('button', { name: 'Try in sandbox' }).click();
    await page.waitForTimeout(3000);
    await shot('08-lab-virus', 'a marsh virus on the bench, let loose in the sandbox');
    try {
      await page.getByTestId('binding').waitFor({ timeout: 5000 });
      // Pull robots too, so the virus has receptors to try its coats on.
      await page.getByLabel('Kind', { exact: true }).selectOption('');
      await page.getByRole('list', { name: 'Binding by site' }).waitFor({ timeout: 15000 });
      await page.waitForTimeout(300);
      await page.locator('.lab-right').screenshot({ path: `${dir}/08d-lab-binding.png` });
      console.log("shot - 08d-lab-binding: the virus's coats against the robots' receptors");
    } catch (e) {
      console.log(`binding shot failed: ${e.message.split('\n')[0]}`);
    }
    await page.getByLabel('Classic virus').selectOption('imp');
    await page.getByRole('button', { name: 'Try in sandbox' }).click();
    await page.waitForTimeout(3000);
    await shot('08a-lab-classic', 'the imp, a classic virus, let loose in the sandbox');
    await page.getByLabel('Kind', { exact: true }).selectOption('');
    await sample.getByRole('button').first().waitFor({ timeout: 15000 });
    await page.getByRole('button', { name: 'Tree', exact: true }).click();
    await page.getByRole('group', { name: 'Family tree' }).waitFor({ timeout: 10000 });
    await page.waitForTimeout(300);
    await shot('08b-lab-tree', 'the marsh sample as a family tree');
    await page.getByRole('button', { name: 'Run a tournament in marsh' }).click();
    await page.getByTestId('tournament').waitFor({ timeout: 90000 });
    await page.getByTestId('tournament').scrollIntoViewIfNeeded();
    await page.waitForTimeout(300);
    await shot('08c-lab-tournament', 'the classic viruses and the worm duelling in a copy of the marsh');
  } catch (e) {
    console.log(`lab shots failed: ${e.message.split('\n')[0]}`);
  }

  try {
    // The monitoring centre with the rules controller on, then the fog.
    await page.getByRole('tab', { name: 'Monitor' }).click();
    await page.locator('section.watch-env[data-env="home"]').waitFor({ timeout: 15000 });
    await page.getByLabel('Controller mode').selectOption('rules');
    await page.getByRole('button', { name: 'Apply', exact: true }).click();
    await page.getByLabel('Awareness').click();
    await page.getByLabel('Worry threshold').waitFor({ timeout: 10000 });
    await page.getByLabel('Pain signal').click();
    await page.getByLabel('Pain jump').waitFor({ timeout: 10000 });
    await page.getByLabel('Random audits').click();
    await page.waitForFunction(() => document.querySelector('input[aria-label="Random audits"]')?.checked, null, { timeout: 10000 });
    await page.locator('section.watch-env[data-env="marsh"]').getByRole('button', { name: 'Deep scan' }).click();
    await page.waitForTimeout(30000);
    await shot('09-monitor', 'the monitor after a while with the rules controller, awareness, the pain signal and random audits on, after a deep scan of marsh');
    await page.getByTestId('variety').scrollIntoViewIfNeeded();
    await shot('09b-variety', 'the variety ledger: threats, responses and the gap per world');
    await page.getByTestId('scoreboard').scrollIntoViewIfNeeded();
    await shot('09c-scoreboard', 'the scoreboard: each setup of the centre, raced');
    await page.getByLabel('Fog of war').click();
    await page.getByText('fog of war: pages see only estimates').waitFor({ timeout: 10000 });
    await page.getByRole('tab', { name: 'Canvas' }).click();
    await page.waitForTimeout(3000);
    await pick('marsh');
    await page.waitForTimeout(1500);
    await shot('10-fog-galaxy', 'the Galaxy in the fog: estimates only');
    await toCanvas();
    await page.waitForTimeout(1000);
    await shot('10a-fog-panel', 'the Environments panel in the fog: estimates only');
    await page.getByRole('tab', { name: 'Monitor' }).click();
    await page.getByLabel('Fog of war').click();
    await page.getByLabel('Awareness').click();
    await page.getByLabel('Pain signal').click();
    await page.getByLabel('Random audits').click();
    await page.getByLabel('Controller mode').selectOption('off');
    await page.getByRole('button', { name: 'Apply', exact: true }).click();
    await page.getByText('pages see the truth').waitFor({ timeout: 10000 });
    await page.getByRole('tab', { name: 'Canvas' }).click();
  } catch (e) {
    console.log(`monitor shots failed: ${e.message.split('\n')[0]}`);
  }

  try {
    // The EVA look (EVA-UI) in the Lab and Monitor, beside the pixel shots
    // above: the ribosome scope on an infected robot, then the Monitor.
    await page.getByRole('tab', { name: 'Lab' }).click();
    await page.getByLabel('Look of the Lab and Monitor').selectOption('original');
    await page.locator('.eu-shell.gs-eva').waitFor({ timeout: 10000 });
    await page.waitForFunction(() => [...document.styleSheets].some(s => (s.href || '').includes('/ui/eva/skin.css')), null, { timeout: 10000 });
    await page.waitForTimeout(1500); // the fonts
    const envSelect = page.getByLabel('Environment', { exact: true });
    const sample = page.getByRole('list', { name: 'Organisms pulled' });
    const goto = page.getByRole('button', { name: 'Go to the virus' });
    // An infected robot on the bench, at its viral bytes: preferably one
    // whose virus broke a weapon gene, so the knockout alarm is up.
    let found = false;
    let flashing = 0;
    let tries = 0;
    for (const env of ['marsh', 'highlands', 'dunes', 'canyon', 'home']) {
      if (await envSelect.locator(`option[value="${env}"]`).count() === 0) continue;
      await envSelect.selectOption(env);
      await page.getByLabel('Kind', { exact: true }).selectOption('host');
      await page.waitForTimeout(1500);
      const sick = sample.getByRole('button').filter({ hasText: /host I ·/ });
      const n = await sick.count();
      for (let i = 0; i < n && !flashing && tries < 16; i++) {
        await sick.nth(i).click();
        await page.waitForTimeout(200);
        if ((await goto.count()) > 0 && await goto.isEnabled()) {
          found = true;
          tries++;
          await goto.click();
          await page.waitForTimeout(700);
          flashing = await page.locator('.eu-af').count();
        }
      }
      console.log(`eva: ${n} infected robots in ${env}${found ? ', one on the bench' : ''}${flashing ? ' with a knockout' : ''}`);
      if (flashing || tries >= 16) break;
    }
    if (found) {
      console.log(`eva: knockout flash ${flashing ? 'showing' : 'not showing (the virus went in between genes)'}`);
      await shot('14-eva-lab-knockout', 'the EVA look: the ribosome scope at the bytes a virus wrote in' + (flashing ? ', the knockout alarm up' : ''));
      await page.locator('.eva-scope').first().screenshot({ path: `${dir}/14k-eva-knockout-contained.png` });
      console.log('shot - 14k-eva-knockout-contained: the knockout alarm inside the ribosome scope');
      await page.waitForTimeout(3000);
      await page.locator('.lab-bench').screenshot({ path: `${dir}/14a-eva-lab-scope.png` });
      console.log('shot - 14a-eva-lab-scope: the bench in the EVA look, the trace in the viral bytes after the alarm');
      for (let i = 0; i < 40; i++) await page.getByRole('button', { name: 'Back one instruction' }).click();
      for (let i = 0; i < 7; i++) await page.getByRole('button', { name: 'Read one instruction' }).click();
    } else {
      await sample.getByRole('button').first().click();
      for (let i = 0; i < 7; i++) await page.getByRole('button', { name: 'Read one instruction' }).click();
    }
    await page.waitForTimeout(500);
    await shot('14b-eva-lab-own-gene', 'the EVA look: the ribosome stepped a few instructions into the robot\'s genome');
    await page.locator('.eva-scope').first().screenshot({ path: `${dir}/14t-eva-byte-trace.png` });
    console.log('shot - 14t-eva-byte-trace: the byte trace, one step per byte, the marker on the stepper\'s byte');
    await page.getByLabel('Look of the Lab and Monitor').selectOption('modern');
    await page.waitForTimeout(800);
    await shot('14c-eva-lab-modern', 'the Lab in EVA-UI\'s Modern theme');
    await page.getByLabel('Look of the Lab and Monitor').selectOption('original');
    // A phone width while the bench still holds the robot (the Lab forgets
    // it once we leave the tab).
    await page.setViewportSize({ width: 390, height: 844 });
    await page.waitForTimeout(500);
    await page.locator('.eva-scope').scrollIntoViewIfNeeded();
    await page.waitForTimeout(500);
    await shot('14d-eva-lab-narrow', 'the Lab in the EVA look, 390 wide, at the scope');
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.getByRole('tab', { name: 'Monitor' }).click();
    await page.locator('section.watch-env[data-env="home"]').waitFor({ timeout: 15000 });
    await page.waitForTimeout(1500);
    await shot('15-eva-monitor', 'the Monitor in the EVA look, its headline numbers as EVA readouts');
    await page.getByLabel('Look of the Lab and Monitor').selectOption('mono');
    await page.waitForTimeout(800);
    await shot('15a-eva-monitor-mono', 'the Monitor in EVA-UI\'s Mono theme');
    await page.setViewportSize({ width: 390, height: 844 });
    await page.getByLabel('Look of the Lab and Monitor').selectOption('original');
    await page.waitForTimeout(800);
    await shot('15b-eva-monitor-narrow', 'the Monitor in the EVA look, 390 wide');
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.getByLabel('Look of the Lab and Monitor').selectOption('pixel');
    await page.getByRole('tab', { name: 'Canvas' }).click();
  } catch (e) {
    console.log(`eva shots failed: ${e.message.split('\n')[0]}`);
    await page.setViewportSize({ width: 1440, height: 900 }).catch(() => {});
    await page.evaluate(() => localStorage.setItem('gensymbiosis-look', 'pixel')).catch(() => {});
  }

  try {
    // Night on home: wait for it (a day is 256 ticks, two minutes), then
    // look at the canvas and what home has learnt in its dreams.
    await page.getByRole('tab', { name: 'Canvas' }).click();
    await pick('home');
    // Wait for the next nightfall unless it's early in the night already
    // (192 ticks of day, 64 of night, two ticks a second).
    const envs = await (await fetch(`${base}/api/environments`, { headers: { accept: 'application/json' } })).json();
    const hour = envs.environments.find((e) => e.id === 'home').census.tick % 256;
    const wait = hour >= 192 && hour < 220 ? 0 : ((192 - hour + 256) % 256) * 500;
    console.log(`waiting ${wait / 1000}s for night on home (hour ${hour})`);
    await page.waitForTimeout(wait);
    await page.getByTestId('environment-detail').getByTestId('night').waitFor({ timeout: 20000 });
    await toCanvas();
    await page.waitForTimeout(6000);
    await shot('11-canvas-night', 'night on home: the canvas darkens, and the panel lists its learnt words');
  } catch (e) {
    console.log(`night shots failed: ${e.message.split('\n')[0]}`);
  }

  // A phone: the canvas, a touch pan and pinch, and a robot's profile, at
  // 390 by 844 with touch.
  try {
    const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true, deviceScaleFactor: 2 });
    const phone = await ctx.newPage();
    const snap = async (name, what) => {
      await phone.screenshot({ path: `${dir}/${name}.png` });
      console.log(`shot - ${name}: ${what}`);
    };
    await phone.goto(`${base}/ui/`);
    await phone.locator('[data-testid=stage] canvas').waitFor({ timeout: 20000 });
    await phone.getByTestId('side-picker').waitFor({ timeout: 15000 });
    await snap('13a-phone-pick-side', 'a phone: picking a side');
    await phone.getByTestId('side-picker').locator('[data-env="dunes"]').click();
    await phone.waitForTimeout(8000);
    await snap('13-phone-canvas', 'a phone, 390 by 844: on the Dunes side, watching the dunes');
    const box = await phone.locator('[data-testid=stage] canvas').boundingBox();
    const cdp = await ctx.newCDPSession(phone);
    const touch = (type, points) => cdp.send('Input.dispatchTouchEvent', { type, touchPoints: points });
    const cx = box.x + box.width / 2, cy = box.y + box.height / 2;
    const zoom = () => phone.evaluate(() => gensymbiosis.ui.page.stage.debug().zoom);
    const before = await zoom();
    // Pinch out: two fingers moving apart.
    await touch('touchStart', [{ x: cx - 20, y: cy, id: 1 }, { x: cx + 20, y: cy, id: 2 }]);
    for (let i = 1; i <= 8; i++) {
      await touch('touchMove', [{ x: cx - 20 - 12 * i, y: cy, id: 1 }, { x: cx + 20 + 12 * i, y: cy, id: 2 }]);
      await phone.waitForTimeout(30);
    }
    await touch('touchEnd', []);
    const pinched = await zoom();
    // Pan: one finger dragging left.
    await touch('touchStart', [{ x: cx + 80, y: cy, id: 1 }]);
    for (let i = 1; i <= 8; i++) {
      await touch('touchMove', [{ x: cx + 80 - 20 * i, y: cy, id: 1 }]);
      await phone.waitForTimeout(30);
    }
    await touch('touchEnd', []);
    console.log(`phone zoom: ${before} before the pinch, ${pinched} after`);
    await phone.waitForTimeout(500);
    await snap('13b-phone-pinched', `a phone after pinching out (zoom ${before} to ${pinched}) and dragging left`);
    // A tap in the pan or pinch can open a robot's card; close it so the
    // close-ups show the battlefield.
    if (await phone.getByTestId('profile').isVisible()) await phone.getByTestId('profile').getByLabel('Close').click();
    try {
      // Zoomed in on the Replicator: robot outlines and its health ring,
      // with no stray diagonal lines (NaN corners) through them.
      await phone.evaluate(() => gensymbiosis.ui.page.stage.focus(0.5, 0.5, 3));
      await phone.waitForTimeout(1500);
      const nan = await phone.evaluate(() => gensymbiosis.ui.page.stage.debug()['nan-points']);
      console.log(`phone nan-points zoomed in: ${nan}`);
      await snap('13e-phone-tactical-close', `a phone zoomed in on the Replicator in Tactical: ${nan} NaN corners in the drawing`);
      await phone.evaluate(() => gensymbiosis.ui.page.stage.focus(0.3, 0.3, 3));
      await phone.waitForTimeout(1500);
      await snap('13f-phone-tactical-robots', 'a phone zoomed in on Tactical robots: outlines only, no stray lines');
    } catch (e) {
      console.log(`phone close-up failed: ${e.message.split('\n')[0]}`);
    }
    try {
      await phone.getByTestId('squad-bar').getByTestId('flywheel-open').click();
      const fw = await phone.getByTestId('flywheel-wheel').boundingBox();
      const fx = fw.x + fw.width / 2, fy = fw.y + fw.height / 2, fr = fw.width * 0.35;
      // A swipe round the wheel with one finger, let go quickly.
      await touch('touchStart', [{ x: fx + fr, y: fy, id: 1 }]);
      for (let i = 1; i <= 18; i++) {
        const a = (i * Math.PI) / 6;
        await touch('touchMove', [{ x: fx + fr * Math.cos(a), y: fy + fr * Math.sin(a), id: 1 }]);
        await phone.waitForTimeout(16);
      }
      await touch('touchEnd', []);
      await phone.waitForTimeout(400);
      console.log(`phone flywheel speed: ${await phone.getByTestId('flywheel-wheel').getAttribute('data-speed')} rad/s`);
      await snap('13d-phone-flywheel', 'a phone: the flywheel after a swipe round it');
      await phone.getByTestId('flywheel-close').click();
    } catch (e) {
      console.log(`phone flywheel failed: ${e.message.split('\n')[0]}`);
    }
    const card = phone.getByTestId('profile');
    for (let i = 0; i < 60 && !(await card.isVisible()); i++) {
      const { pressed } = await pressRobot(phone, i);
      await phone.waitForTimeout(pressed ? 150 : 1000);
    }
    await card.waitFor({ timeout: 2000 });
    await phone.waitForTimeout(600);
    await snap('13c-phone-profile', "a phone: a robot's profile card");
    // What runs off the side of a 390-wide screen, and buttons too small
    // for a thumb, on each screen.
    const fit = (name) => phone.evaluate((name) => {
      const w = document.documentElement.clientWidth;
      const clips = (el) => { const o = getComputedStyle(el).overflowX; return o !== 'visible'; };
      const off = (el) => {
        const r = el.getBoundingClientRect();
        if (r.width === 0 || r.right <= w + 1) return false;
        for (let a = el.parentElement; a && a !== document.body; a = a.parentElement) {
          if (clips(a) && a.getBoundingClientRect().right <= w + 1) return false;
        }
        return true;
      };
      const all = [...document.querySelectorAll('body *')].filter(off);
      const outer = all.filter((el) => !all.includes(el.parentElement));
      const label = (el) => `${el.tagName.toLowerCase()}${el.className && typeof el.className === 'string' ? '.' + el.className.trim().split(/\s+/).join('.') : ''} (${Math.round(el.getBoundingClientRect().right)})`;
      const small = [...document.querySelectorAll('button, [role=tab], select, a.button')].filter((el) => {
        const r = el.getBoundingClientRect();
        return r.width > 0 && r.height > 0 && r.height < 32 && r.bottom > 0 && r.top < innerHeight;
      });
      return `${name}: page ${document.documentElement.scrollWidth} wide; off the side: ${outer.slice(0, 8).map(label).join(', ') || 'nothing'}; `
        + `${small.length} small buttons in view${small.length ? ' (' + small.slice(0, 6).map((el) => `${(el.textContent || el.getAttribute('aria-label') || '').trim().slice(0, 16)} ${Math.round(el.getBoundingClientRect().height)}px`).join(', ') + ')' : ''}`;
    }, name);
    console.log(`phone fit - ${await fit('canvas with a robot card')}`);
    try {
      await phone.getByTestId('profile-study').click();
      await phone.locator('main.lab').waitFor({ timeout: 10000 });
      await phone.waitForTimeout(1500);
      console.log(`phone fit - ${await fit('lab')}`);
      await snap('13g-phone-lab', 'a phone: the Lab with that robot on the bench');
      await phone.locator('.eva-scope, .genome-map').first().scrollIntoViewIfNeeded().catch(() => {});
      await phone.waitForTimeout(500);
      await snap('13h-phone-lab-scope', 'a phone: the Lab, further down');
      await phone.getByRole('tab', { name: 'Monitor' }).click();
      await phone.locator('main.monitor').waitFor({ timeout: 10000 });
      await phone.waitForTimeout(1500);
      console.log(`phone fit - ${await fit('monitor')}`);
      await snap('13i-phone-monitor', 'a phone: the Monitor');
      await phone.evaluate(() => { const m = document.querySelector('main.monitor'); m.closest('main, #app').scrollTop = 900; window.scrollTo(0, 900); });
      await phone.waitForTimeout(500);
      await snap('13j-phone-monitor-down', 'a phone: the Monitor, further down');
      await phone.getByRole('tab', { name: 'Galaxy' }).click();
      await phone.waitForTimeout(2500);
      console.log(`phone fit - ${await fit('galaxy')}`);
      await snap('13k-phone-galaxy', 'a phone: the Galaxy');
      await phone.getByRole('tab', { name: 'Canvas' }).click();
      await phone.waitForTimeout(1500);
      console.log(`phone fit - ${await fit('canvas')}`);
      await snap('13l-phone-canvas-toolbar', 'a phone: the canvas toolbar and orders');
    } catch (e) {
      console.log(`phone screens failed: ${e.message.split('\n')[0]}`);
    }
    await ctx.close();
  } catch (e) {
    console.log(`phone shots failed: ${e.message.split('\n')[0]}`);
  }

  // The cell dish: on a phone first (390 by 844, touch), then on a PC.
  try {
    const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true, deviceScaleFactor: 2 });
    const phone = await ctx.newPage();
    const snap = async (name, what) => {
      await phone.screenshot({ path: `${dir}/${name}.png` });
      console.log(`shot - ${name}: ${what}`);
    };
    const counts = () => phone.evaluate(() => JSON.stringify(gensymbiosis.ui.cells.debug()));
    await phone.goto(`${base}/ui/?view=cells&mode=versus`);
    await phone.getByTestId('cells-dish').waitFor({ timeout: 20000 });
    await phone.waitForTimeout(15000);
    console.log(`cells after 15s: ${await counts()}`);
    await snap('21-cells-phone', 'a phone, 390 by 844: the cell dish, yours warm, the rival cool, food green');
    // Nudge: pick type 1 toward type 2 and let the slider go at a strong pull.
    await phone.getByTestId('cells-m-0-1').tap();
    await phone.getByTestId('cells-slider').evaluate((el) => {
      const set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
      set.call(el, '0.9');
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await phone.waitForTimeout(12000);
    console.log(`cells after a nudge: ${await counts()}`);
    await snap('21a-cells-phone-nudged', 'a phone: 12 seconds after pulling type 1 toward type 2 (energy spent)');
    await phone.getByTestId('cells-drift').scrollIntoViewIfNeeded();
    await phone.waitForTimeout(500);
    await snap('21b-cells-phone-panel', 'a phone: the panel under the dish, with the drive dial and drift');
    await phone.waitForTimeout(60000);
    console.log(`cells after 90s: ${await counts()}`);
    await ctx.close();
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(`${base}/ui/?view=cells&mode=versus`);
    await page.getByTestId('cells-dish').waitFor({ timeout: 20000 });
    await page.waitForTimeout(20000);
    await shot('21c-cells-desktop', 'the cell dish on a PC, with the panel beside it');
  } catch (e) {
    console.log(`cells shots failed: ${e.message.split('\n')[0]}`);
  }

  // The bench on a phone after round 4: upright (nothing hidden under the
  // browser's bar), losing a type, the dev panel, sideways, then on a PC.
  try {
    const ctx = await browser.newContext({ viewport: { width: 390, height: 780 }, isMobile: true, hasTouch: true, deviceScaleFactor: 2 });
    const phone = await ctx.newPage();
    const snap = async (name, what) => {
      await phone.screenshot({ path: `${dir}/${name}.png` });
      console.log(`shot - ${name}: ${what}`);
    };
    const state = () => phone.evaluate(() => JSON.stringify(gensymbiosis.ui.bench.debug()));
    const fit = () => phone.evaluate(() => {
      const last = document.querySelector('[data-testid=lever-row-2]');
      const r = last && last.getBoundingClientRect();
      return `page ${document.documentElement.scrollHeight}x${document.documentElement.scrollWidth} in a ${innerHeight}x${innerWidth} window; last slider bottom ${r ? Math.round(r.bottom) : 'none'}`;
    });
    const release = (testid, value) => phone.getByTestId(testid).evaluate((el, v) => {
      const set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
      set.call(el, String(v));
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
    }, value);
    await phone.goto(`${base}/ui/?view=cells&mode=bench&dev=1`);
    await phone.getByTestId('bench-view').waitFor({ timeout: 20000 });
    await phone.waitForTimeout(10000);
    console.log(`bench4 upright: ${await fit()}; ${await state()}`);
    await snap('24-bench-phone', 'a phone upright, 390 by 780: the starting mist after 10 s, Stick together not done yet (order well under 0.3)');
    await phone.getByTestId('bench-goals-done').tap();
    await phone.waitForTimeout(400);
    await snap('24-bench-phone-goals', 'a phone: the goals list, opened from the goals-done count on the goal line');
    await phone.getByTestId('bench-goals-done').tap();
    // round 5: liking everyone pulls the mist into clumps, which should
    // finish Stick together and plant the food patch
    for (const i of [0, 1, 2]) await release(`lever-row-${i}`, 0.3);
    let goal = 0;
    for (let k = 0; k < 40 && goal < 1; k++) {
      await phone.waitForTimeout(500);
      goal = JSON.parse(await state()).goal;
    }
    await phone.waitForTimeout(1500);
    console.log(`bench5 stick together after likes everyone 0.3: ${await state()}`);
    await snap('25-bench-phone-food-patch', 'a phone: Stick together done once the cells clumped; the food patch with its target ring, pulse and arrow');
    await phone.waitForTimeout(8000);
    console.log(`bench5 food patch 9 s on: ${await state()}`);
    await snap('25a-bench-phone-food-later', 'a phone: the food patch a few seconds later, after the pulse');
    // round 6: scent drops run out when spammed; add and transmute
    const dish = phone.getByTestId('cells-dish');
    const box = await dish.boundingBox();
    const at = (fx, fy) => ({ position: { x: box.width * fx, y: box.height * fy } });
    const ready = () => phone.locator('[data-testid=bench-scent-charges] .ov-charge.ready').count();
    console.log(`bench6 scent drops ready before: ${await ready()}`);
    for (const fx of [0.3, 0.4, 0.5, 0.6, 0.7]) await dish.tap(at(fx, 0.4));
    console.log(`bench6 scent drops ready after 5 quick taps: ${await ready()}; scents live: ${JSON.parse(await state()).scents ?? 'n/a'}`);
    await snap('26-bench-phone-scent-spent', 'a phone: after five quick taps, the three scent drops are used up (empty dots, bottom right)');
    await phone.waitForTimeout(2500);
    console.log(`bench6 scent drops ready 2.5 s later: ${await ready()}`);
    const counts = async () => JSON.stringify(JSON.parse(await state()).reading['per-type']);
    console.log(`bench6 counts before add: ${await counts()}`);
    await phone.getByTestId('bench-tool-add').tap();
    await phone.waitForTimeout(300);
    await snap('26a-bench-phone-add-pick', 'a phone: Add opened, picking a colour');
    await phone.getByTestId('bench-tool-add-1').tap();
    await phone.waitForTimeout(300);
    await snap('26b-bench-phone-add-armed', 'a phone: Add armed with orange, waiting for a tap on the dish');
    await dish.tap(at(0.5, 0.5));
    await phone.waitForTimeout(1200);
    console.log(`bench6 counts after adding orange: ${await counts()}; store ${JSON.parse(await state()).store}`);
    await snap('26c-bench-phone-added', 'a phone: eight orange cells added in the middle');
    await phone.getByTestId('bench-tool-turn').tap();
    await phone.getByTestId('bench-tool-turn-2').tap();
    await dish.tap(at(0.5, 0.5));
    await phone.waitForTimeout(800);
    console.log(`bench6 counts after transmuting to pink: ${await counts()}; store ${JSON.parse(await state()).store}`);
    await phone.getByTestId('part-self').tap();
    await release('lever-self-0', 0.8);
    await phone.waitForTimeout(6000);
    await snap('24a-bench-phone-self', 'a phone: the Self switch, after turning yellow toward liking itself');
    await phone.getByTestId('tab-gauges').tap();
    await phone.waitForTimeout(15000);
    console.log(`bench4 after 30s: ${await state()}`);
    await snap('24b-bench-phone-gauges', 'a phone: the Gauges group');
    await phone.getByTestId('tab-dev').tap();
    await phone.waitForTimeout(400);
    await snap('24c-bench-phone-dev', 'a phone: the dev panel (?dev=1)');
    await phone.getByTestId('dev-kill-1').tap();
    await phone.waitForTimeout(1500);
    console.log(`bench4 after killing a type: ${await state()}`);
    await snap('24d-bench-phone-lost', 'a phone: a type died out, so the dish pauses and offers Rewind 10 s or New dish');
    await phone.getByTestId('bench-lost-rewind').tap();
    await phone.waitForTimeout(600);
    await snap('24e-bench-phone-lost-rewind', 'a phone: after Rewind 10 s, at the oldest moment kept');
    await phone.getByTestId('bench-resume').tap();
    await phone.waitForTimeout(3000);
    console.log(`bench4 after resuming from the loss: ${await state()}`);
    await phone.setViewportSize({ width: 844, height: 360 });
    await phone.waitForTimeout(2500);
    console.log(`bench4 sideways: ${await fit()}`);
    await snap('24f-bench-phone-landscape', 'a phone sideways, 844 by 360');
    await phone.waitForTimeout(8000);
    console.log(`bench4 frame rate on the CI phone: ${await state()}`);
    await ctx.close();
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(`${base}/ui/?view=cells&mode=bench`);
    await page.getByTestId('bench-view').waitFor({ timeout: 20000 });
    await page.waitForTimeout(12000);
    await shot('24g-bench-desktop', 'the learning bench on a PC');
  } catch (e) {
    console.log(`bench shots failed: ${e.message.split('\n')[0]}`);
  }

  // Storm with a keyboard and mouse, for a game night on laptops: WASD
  // engines, the mouse aims, left click fires, right click and the wheel
  // swap bolts.
  try {
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(`${base}/ui/index.html?view=storm`);
    await page.getByTestId('storm-go').waitFor({ timeout: 20000 });
    const sg = () => page.evaluate(() => gensymbiosis.ui.storm.debug());
    console.log(`storm keys hint: ${await page.getByTestId('storm-keys-hint').innerText()}`);
    await shot('27-storm-desktop-start', 'Storm on a PC: the start screen with the one-line key hint');
    // the three-stage storm has two bolts to swap
    let g = await sg();
    const id = g.stage ? 'storm-go' : 'storm-go-other';
    await page.getByTestId(id).click();
    await page.waitForTimeout(1500);
    g = await sg();
    if (!g.stage) await page.getByTestId('storm-go-third').click().catch(() => {});
    const field = await page.getByTestId('storm-field').boundingBox();
    const fx = (x) => field.x + field.width * x, fy = (y) => field.y + field.height * y;
    g = await sg();
    console.log(`storm7 started: phase ${g.phase}, stage ${g.stage}, loaded ${g.loaded}, ship ${JSON.stringify(g.ship)}`);
    // aim: the mouse to the right of the ship
    await page.mouse.move(fx(Math.min(0.95, g.ship.x + 0.3)), fy(g.ship.y));
    await page.waitForTimeout(600);
    g = await sg();
    console.log(`storm7 mouse to the right: heading ${g.ship.heading.toFixed(2)} (0 is right)`);
    // engines: hold S, the ship should drift down the screen while still aiming right
    const y0 = g.ship.y;
    await page.keyboard.down('KeyS');
    await page.waitForTimeout(700);
    await page.keyboard.up('KeyS');
    g = await sg();
    console.log(`storm7 after S held: vy ${g.ship.vy.toFixed(3)}, y ${y0.toFixed(3)} -> ${g.ship.y.toFixed(3)}, heading ${g.ship.heading.toFixed(2)}`);
    // swap with the right button, then with the wheel
    const before = g.loaded;
    await page.mouse.click(fx(0.7), fy(0.3), { button: 'right' });
    await page.waitForTimeout(200);
    const afterRight = (await sg()).loaded;
    await page.mouse.wheel(0, 120);
    await page.waitForTimeout(300);
    const afterWheel = (await sg()).loaded;
    console.log(`storm7 bolts: ${before} -> right click ${afterRight} -> wheel ${afterWheel}`);
    // fire: hold the left button
    await page.mouse.move(fx(0.7), fy(0.3));
    await page.mouse.down();
    await page.waitForTimeout(500);
    await shot('27a-storm-desktop-firing', 'Storm on a PC: aiming with the mouse and firing with the left button');
    await page.mouse.up();
    g = await sg();
    console.log(`storm7 after firing: shots ${JSON.stringify(g.shots)}, bolts in the air ${g.bolts ? g.bolts.length : 'n/a'}, phase ${g.phase}`);
  } catch (e) {
    console.log(`storm shots failed: ${e.message.split('\n')[0]}`);
  }

} finally {
  await browser.close();
}
