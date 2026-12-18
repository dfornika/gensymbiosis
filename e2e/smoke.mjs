// Headless check that the UI is interactive: type, define, call, see the log.
// Needs a running server with evolution on and a built UI. Usage:
//   BASE_URL=http://127.0.0.1:8080 TOKEN=dev-token node e2e/smoke.mjs
// Uses an installed Chrome (playwright-core downloads no browser).
import { chromium } from 'playwright-core';

const base = process.env.BASE_URL ?? 'http://127.0.0.1:8080';
const token = process.env.TOKEN ?? 'dev-token';

function check(ok, what) {
  if (!ok) throw new Error(`smoke check failed: ${what}`);
  console.log(`ok - ${what}`);
}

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

const browser = await chromium.launch({ channel: 'chrome' });
const errors = [];

// What each page's socket said lately, and its console, to print when a
// wait for a battlefield times out.
const trail = new Map();
const watchWire = (p, who) => {
  const t = { who, frames: [], notes: [] };
  trail.set(p, t);
  const keep = (a, x) => { a.push(x); if (a.length > 40) a.shift(); };
  const at = () => new Date().toISOString().slice(14, 23);
  p.on('console', (m) => keep(t.notes, `${at()} ${m.type()}: ${m.text()}`));
  p.on('websocket', (ws) => {
    keep(t.frames, `${at()} open ${ws.url()}`);
    ws.on('close', () => keep(t.frames, `${at()} closed`));
    const read = (dir) => (f) => {
      try {
        const m = JSON.parse(f.payload);
        if (m.type === 'battle') {
          const last = t.frames[t.frames.length - 1];
          const tag = `${dir} battle ${m.env}`;
          if (last && last.endsWith(tag + ' …')) return;
          if (last && last.endsWith(tag)) { t.frames[t.frames.length - 1] = last + ' …'; return; }
          keep(t.frames, `${at()} ${tag}`);
        } else if (m.type !== 'census') {
          keep(t.frames, `${at()} ${dir} ${m.type}${'env' in m ? ' ' + m.env : ''}${m.message ? ' ' + m.message : ''}`);
        }
      } catch (_) { /* not JSON */ }
    };
    ws.on('framereceived', read('in'));
    ws.on('framesent', read('out'));
  });
};
const dump = async (p, why) => {
  const t = trail.get(p);
  const d = await p.evaluate(() => {
    try {
      const d = gensymbiosis.ui.page.stage.debug();
      return { env: d.env, robots: d.robots.length, fog: !!d.fog, url: location.hash,
               pressed: [...document.querySelectorAll('[data-testid="look-at"][aria-pressed="true"]')].map((b) => b.dataset.env),
               canvas: document.querySelector('[data-testid="canvas-env"]')?.dataset.env };
    } catch (e) { return { error: String(e) }; }
  }).catch((e) => ({ error: String(e) }));
  console.log(`# ${why} (${t?.who ?? '?'}): ${JSON.stringify(d)}`);
  for (const l of t?.frames ?? []) console.log(`#   ${l}`);
  for (const l of t?.notes ?? []) console.log(`#   console ${l}`);
};
const orDump = (p, why) => async (e) => { await dump(p, why); throw e; };
try {
  const page = await browser.newPage();
  watchWire(page, 'page');
  page.on('pageerror', (e) => errors.push(e.message));
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });

  await page.goto(`${base}/ui/`);
  await page.getByText('● live').waitFor({ timeout: 45000 });
  check(true, 'page loads and the change feed is live');

  // A new player is asked to pick a side: one button per planet (the
  // station is everyone's).
  {
    const picker = page.getByTestId('side-picker');
    await picker.waitFor({ timeout: 15000 });
    const sides = await picker.getByTestId('pick-side').evaluateAll((bs) => bs.map((b) => b.dataset.env));
    check(sides.join(',') === 'marsh,highlands,dunes', `a new player is asked to pick a planet (${sides})`);
    await picker.locator('[data-env="marsh"]').click();
    await picker.waitFor({ state: 'hidden', timeout: 5000 });
    await page.getByTestId('side-chip').getByText('You: Marsh').waitFor({ timeout: 10000 });
    check(true, 'picking Marsh puts the player on its side');
    const debug = () => gensymbiosis.ui.page.stage.debug();
    const lookAt = async (env) => {
      await page.locator(`[data-testid="look-at"][data-env="${env}"]`).click();
      await page.waitForFunction(`gensymbiosis.ui.page.stage.debug().env === ${JSON.stringify(env)}`, null, { timeout: 30000 })
        .catch(orDump(page, `looking at ${env}`));
    };
    // Fog only on rival planets: none on your own planet (where picking
    // takes you) or on the station.
    await page.waitForFunction(() => { const d = gensymbiosis.ui.page.stage.debug(); return d.env === 'marsh' && d.robots.length > 0 && !d.fog; }, null, { timeout: 30000 });
    check(true, 'your own planet has no fog');
    await lookAt('dunes');
    await page.waitForFunction(() => {
      const f = gensymbiosis.ui.page.stage.debug().fog;
      return f && f.cells === 600;
    }, null, { timeout: 15000 });
    check(true, 'a rival planet comes through your fog of war');
    await lookAt('home');
    await page.waitForFunction(() => { const d = gensymbiosis.ui.page.stage.debug(); return d.robots.length > 0 && !d.fog; }, null, { timeout: 15000 });
    check(!(await page.evaluate(debug)).fog, 'and the station has none for anyone');
    await lookAt('marsh');

    // Orders: pick the squad on screen, give it a mode, let it go.
    const bar = page.getByTestId('squad-bar');
    await bar.waitFor({ timeout: 10000 });
    // Early on, your robots may all be off screen or not born yet: keep trying.
    let picked = false;
    for (let i = 0; i < 45 && !picked; i++) {
      await bar.getByTestId('squad-pick').click();
      picked = await bar.getByTestId('squad-count').isVisible();
      if (!picked) await page.waitForTimeout(1000);
    }
    check(picked, `the Squad button picks your robots on screen (${picked ? await bar.getByTestId('squad-count').textContent() : 'none'})`);
    await bar.locator('[data-mode="hold"]').click();
    await bar.locator('[data-mode="hold"][aria-pressed="true"]').waitFor({ timeout: 5000 });
    check(true, 'the picked robots are told to hold');
    await bar.getByTestId('squad-free').click();
    await bar.getByTestId('squad-pick').waitFor({ timeout: 5000 });
    check(true, 'let go, they go back to doing as they please');

    // Building: on your own world, the Build button opens the tools.
    await bar.getByTestId('build-open').click();
    const energy = await bar.getByTestId('build-energy').textContent();
    check(/⚡ \d+/.test(energy), `the build tools show what your robots can spend (${energy})`);
    await bar.getByTestId('build-done').click();
    await bar.getByTestId('squad-pick').waitFor({ timeout: 5000 });
    check(true, 'done building, back to the squad');
    await lookAt('home');
  }

  // The canvas page: the server's robots under a drift of dust, in compiled code.
  const drawn = () => page.evaluate(() => gensymbiosis.ui.page.stage.debug().shapes);
  const waitDrawn = (pred, what) =>
    page.waitForFunction(`(${pred.toString()})(gensymbiosis.ui.page.stage.debug().shapes)`, null, { timeout: 15000 })
      .then(() => check(true, what));
  // The world: {dust, robots, census, shapes, screen: {robots}}.
  const worldIn = (p, pred, what, timeout = 15000) =>
    p.waitForFunction(`(${pred.toString()})(gensymbiosis.ui.page.stage.debug())`, null, { timeout })
      .catch(orDump(p, what))
      .then(() => check(true, what));
  const knownGood = (w) => w.dust === 70 && w.shapes >= 70;
  await page.locator('[data-testid=stage] canvas').waitFor({ timeout: 15000 });
  await worldIn(page, knownGood, 'the canvas draws its dust');

  {
    // Somewhere with no robot under it (a click on a robot opens its profile).
    const box = await page.locator('[data-testid=stage] canvas').boundingBox();
    const spot = await page.evaluate(() => {
      const rs = gensymbiosis.ui.page.stage.debug().screen.robots;
      for (let y = 0.2; y < 0.9; y += 0.1)
        for (let x = 0.2; x < 0.9; x += 0.1)
          if (rs.every(([rx, ry]) => Math.hypot(rx - x, ry - y) > 0.12)) return [x, y];
      return [0.25, 0.25];
    });
    await page.locator('[data-testid=stage] canvas').click({ position: { x: spot[0] * box.width, y: spot[1] * box.height } });
  }
  check(await page.evaluate(() => gensymbiosis.ui.page.stage.debug().dust) === 70, 'a click on the canvas stirs the dust and adds none');

  await page.getByRole('tab', { name: 'Workbench' }).click();

  // Type like a person, one key at a time, and read the box back.
  const name = page.getByLabel('Name');
  await name.pressSequentially('shout');
  check((await name.inputValue()) === 'shout', 'typing into the name box sticks');

  const tokenBox = page.getByLabel('Token', { exact: true });
  const tokenStatus = page.getByRole('status', { name: 'Token status' });
  await tokenBox.pressSequentially('not-the-token');
  await tokenStatus.getByText('not accepted').waitFor({ timeout: 10000 });
  check(true, 'a wrong token shows as not accepted');
  await tokenBox.fill('');
  await tokenBox.pressSequentially(token);
  await tokenStatus.getByText(/^✓ accepted$/).waitFor({ timeout: 10000 });
  check(true, 'the right token shows as accepted');
  check((await tokenBox.getAttribute('type')) === 'password', 'the token is hidden at first');
  await page.getByRole('button', { name: 'Show token' }).click();
  check((await tokenBox.getAttribute('type')) === 'text' && (await tokenBox.inputValue()) === token,
        'Show displays the token as plain text');
  await page.getByRole('button', { name: 'Hide token' }).click();
  check((await tokenBox.getAttribute('type')) === 'password', 'and Hide hides it again');
  await page.getByLabel('Source').fill('(fn [{:keys [body]}] (clojure.string/upper-case body))');
  await page.getByLabel('Examples').fill('[{"input": {"body": "hi"}, "output": "HI"}]');
  await page.getByRole('button', { name: 'Define' }).click();
  await page.getByText('shout version 1 is live.').waitFor({ timeout: 15000 });
  check(true, 'Define puts version 1 live');

  // The live log and the list pick it up without a reload.
  await page.locator('.log li', { hasText: 'define shout' }).waitFor({ timeout: 30000 });
  check(true, 'the change log shows the new definition');

  await page.locator('.defs li', { hasText: 'shout' }).click();
  await page.getByLabel('Call body').fill('"quiet please"');
  await page.getByRole('button', { name: 'Call' }).click();
  await page.locator('pre.ok', { hasText: 'QUIET PLEASE' }).waitFor({ timeout: 15000 });
  check(true, 'calling the definition returns its result');

  await page.getByRole('button', { name: 'New definition' }).click();
  await page.getByLabel('Name').waitFor({ timeout: 5000 });
  check(true, '"New definition" switches back to an empty form');

  // Starters and the habitat: the view comes over the WebSocket, clicks go back.
  await page.getByRole('button', { name: 'Load Counter' }).click();
  await page.getByText('Loaded counter.').waitFor({ timeout: 15000 });
  const stage = page.locator('.habitat .stage');
  await stage.getByRole('button', { name: '+' }).waitFor({ timeout: 15000 });
  check(true, 'the counter starter loads and its view arrives over the WebSocket');
  await page.getByText('connected: click away').waitFor({ timeout: 15000 });
  await stage.getByRole('button', { name: '+' }).click();
  await stage.getByRole('button', { name: '+' }).click();
  await stage.getByText('2', { exact: true }).waitFor({ timeout: 15000 });
  check(true, 'clicks in the view go back to habitat-step and the new world comes back');

  await page.getByRole('button', { name: 'Load Game of Life' }).click();
  await stage.getByText(/generation 0/).waitFor({ timeout: 15000 });
  await stage.getByRole('button', { name: 'Play' }).click();
  await stage.getByText(/generation [1-9]/).waitFor({ timeout: 15000 });
  check(true, 'the Game of Life starter runs on its own heartbeat');

  // Code both ways. With the token, the canvas page links to the server; a
  // second browser, with no token, watches.
  await page.getByRole('tab', { name: 'Canvas' }).click();
  await page.getByTestId('link').getByText(/linked/).waitFor({ timeout: 15000 });
  check(true, 'with the token the canvas page links to the server');

  const watcher = await (await browser.newContext()).newPage();
  watchWire(watcher, 'watcher');
  watcher.on('pageerror', (e) => errors.push(`watcher: ${e.message}`));
  await watcher.goto(`${base}/ui/`);
  await watcher.getByTestId('link').getByText(/watching/).waitFor({ timeout: 45000 });
  await watcher.getByTestId('side-watch').click({ timeout: 15000 });
  check(true, 'a second player can just watch for now');
  const shapesIn = (p, pred, what) =>
    p.waitForFunction(`(${pred.toString()})(gensymbiosis.ui.page.stage.debug().shapes)`, null, { timeout: 15000 })
      .then(() => check(true, what));
  await worldIn(watcher, knownGood, 'a second page, without the token, watches');

  // The Environments panel shows the world this page shows; its Galaxy
  // button opens the Galaxy screen, with every world on the server and
  // which one the canvas shows. With the token, the canvas can be pointed
  // at another.
  await page.locator('[data-testid="environment-now"][data-env="home"]').waitFor({ timeout: 15000 });
  check((await page.getByTestId('canvas-env').getAttribute('data-env')) === 'home', 'the Environments panel shows home, and says the canvas shows home');
  await page.getByTestId('open-galaxy').click();
  const envMap = (p) => p.getByRole('group', { name: 'Environments map' });
  await envMap(page).getByRole('button').nth(3).waitFor({ timeout: 15000 });
  check((await envMap(page).getByRole('button').count()) === 4, 'its Galaxy button opens the Galaxy, with home and the three starters');
  check(await envMap(page).locator('[data-env="home"]').getAttribute('aria-pressed') === 'true', 'on the world the page shows');
  for (const chart of ['chart-robots', 'chart-energy', 'chart-gates', 'chart-infection']) {
    await page.getByTestId(chart).waitFor({ timeout: 5000 });
  }
  check(true, 'with its four charts');
  await envMap(page).locator('[data-env="marsh"]').click();
  await page.getByTestId('environment-detail').getByText('Crowded and wet', { exact: false }).waitFor({ timeout: 5000 });
  check(true, 'picking an environment shows what it is like');
  await page.getByTestId('environment-detail').locator('.env-numbers').getByText('bloom', { exact: false }).waitFor({ timeout: 5000 });
  check(true, 'marsh grows its food in a bloom');
  await page.getByTestId('environment-detail').getByTestId('words').getByText('Learnt in dreams').waitFor({ timeout: 5000 });
  check(true, 'and what it has learnt in its dreams');
  await page.getByTestId('environment-detail').getByTestId('red-queen').getByText('The commonest coat changed', { exact: false }).waitFor({ timeout: 5000 });
  check(true, 'and a Red Queen chart of receptors against coats');
  await page.getByTestId('environment-detail').getByRole('button', { name: 'Five futures' }).click();
  await page.locator('svg[aria-label="Five futures of the share infected"]').waitFor({ timeout: 60000 });
  check(true, 'the panel runs five futures of a world');
  await page.getByTestId('environment-detail').getByTestId('sweep').getByRole('button', { name: 'Sweep' }).click();
  await page.locator('svg[aria-label="Sweep of contact"]').waitFor({ timeout: 120000 });
  check(true, 'and sweeps a setting to see where it tips');
  await envMap(page).locator('[data-env="highlands"]').click();
  await page.getByTestId('environment-detail').getByTestId('genetic-code').getByText('Genetic code: ochre', { exact: false }).waitFor({ timeout: 5000 });
  check(true, 'the highlands read with their own genetic code');
  await page.getByTestId('environment-detail').getByTestId('rewards').getByText('Pays for sums: sum 2', { exact: false }).waitFor({ timeout: 5000 });
  check(true, 'and pay for sums');
  await envMap(page).locator('[data-env="marsh"]').click();
  await page.getByTestId('environment-detail').getByText('Crowded and wet', { exact: false }).waitFor({ timeout: 5000 });
  check(await watcher.getByRole('button', { name: 'Show on canvas' }).count() === 0
        || await watcher.getByRole('button', { name: 'Show on canvas' }).isDisabled(),
        'without the token, Show on canvas is off');
  await page.getByRole('button', { name: 'Show on canvas' }).click();
  await watcher.locator('[data-testid="canvas-env"][data-env="marsh"]').waitFor({ timeout: 10000 });
  check(true, 'Show on canvas points every page at marsh');
  const envs = await (await fetch(`${base}/api/environments`, { headers: { accept: 'application/json' } })).json();
  check(envs.canvas === 'marsh', 'and the server agrees');
  await envMap(page).locator('[data-env="home"]').click();
  await page.getByRole('button', { name: 'Show on canvas' }).click();
  await page.locator('[data-testid="canvas-env"][data-env="home"]').waitFor({ timeout: 10000 });
  check(true, 'and back to home');
  await envMap(page).locator('[data-env="marsh"]').click();
  await page.getByTestId('galaxy-go').click();
  await page.locator('[data-testid="environment-now"][data-env="marsh"]').waitFor({ timeout: 10000 });
  check(true, 'Go there takes the page to the marsh, and the panel shows it');
  await page.locator('[data-testid="look-at"][data-env="home"]').click();
  await page.locator('[data-testid="environment-now"][data-env="home"]').waitFor({ timeout: 10000 });
  await page.getByRole('button', { name: 'Environments', exact: true }).click();
  check((await page.getByTestId('environment-now').count()) === 0, 'the Environments button hides the panel');
  await page.getByRole('button', { name: 'Environments', exact: true }).click();
  await page.getByTestId('environment-now').waitFor({ timeout: 5000 });
  await worldIn(watcher, (w) => w.census, "and the server's census reaches the pages, for the chart");
  // The switcher along the bottom watches another world's battlefield.
  {
    const marsh = page.locator('[data-testid="look-at"][data-env="marsh"]');
    await marsh.click();
    check(await marsh.getAttribute('aria-pressed') === 'true', 'the switcher watches the marsh');
    await worldIn(page, (w) => w.env === 'marsh' && w.robots.length > 0, "the marsh's robots arrive", 30000);
    const home = page.locator('[data-testid="look-at"][data-env="home"]');
    await home.click();
    check(await home.getAttribute('aria-pressed') === 'true', 'and back to home');
    await worldIn(page, (w) => w.env === 'home', "and home's battle comes back", 30000);
  }
  // Each world's button counts the robots of each side there.
  await page.getByTestId('world-count').first().waitFor({ timeout: 20000 }).catch(() => {});
  check(await page.getByTestId('world-count').count() > 0,
        `the world buttons count robots by side: ${await page.getByTestId('world-count').first().getAttribute('aria-label').catch(() => 'none')}`);
  // Clicking a robot opens its profile card, with a name from its genome.
  // On your own planet, where they roam the open ground (on the station
  // they keep to rooms the buttons can cover).
  await page.locator('[data-testid="look-at"][data-env="marsh"]').click();
  await worldIn(page, (w) => w.env === 'marsh' && w.robots.length > 0, 'robots are on the canvas', 60000);
  {
    const box = await page.getByTestId('stage').boundingBox();
    const card = page.getByTestId('profile');
    for (let i = 0; i < 60 && !(await card.isVisible()); i++) {
      const { pressed } = await pressRobot(page, i);
      await page.waitForTimeout(pressed ? 150 : 500);
    }
    if (!(await card.isVisible())) {
      const d = await page.evaluate(() => {
        const d = gensymbiosis.ui.page.stage.debug();
        return { zoom: d.zoom, robots: d.robots.slice(0, 5), screen: d.screen.robots.slice(0, 5), where: d.where, canvas: [innerWidth, innerHeight] };
      });
      console.log('robot click debug', JSON.stringify(d), JSON.stringify(box));
    }
    check(await card.isVisible(), 'clicking a robot opens its profile');
    const name = await card.getByRole('heading', { level: 2 }).textContent();
    check(/^[A-Z][a-z]+$/.test(name), `and it has a name (${name})`);
    const mecha = card.getByTestId('mecha-portrait');
    check(await mecha.isVisible() && (await mecha.locator('path').count()) > 10,
          `and its mecha, drawn from its genes (${await mecha.getAttribute('data-head')} head, ${await mecha.getAttribute('data-stance')})`);
    await card.getByRole('button', { name: 'Rename' }).click();
    await card.getByLabel('New name').fill('Biscuit');
    await card.getByRole('button', { name: 'Save' }).click();
    await card.getByRole('heading', { name: 'Biscuit' }).waitFor({ timeout: 5000 });
    check((await page.evaluate(() => localStorage.getItem('gensymbiosis-robot-names'))).includes('Biscuit'),
          'renaming it keeps the new name in this browser');
    await card.getByTestId('profile-poke').click();
    check(await card.locator('img.squish').count() === 1, 'poking the portrait squishes it');
    const thought = (await card.getByTestId('profile-thought').textContent()) || '';
    check(thought.length > 4 && !thought.includes('#'), `it says what it's thinking: ${thought}`);
    // Its genes come from the server: a weapons line, unless it died first.
    check(await card.getByTestId('profile-genes').isVisible(), 'the card has a genes section');
    const weapons = card.getByTestId('profile-weapons');
    const gone = card.getByText('It has left the canvas.');
    await weapons.or(gone).first().waitFor({ timeout: 10000 }).catch(() => {});
    check(await weapons.isVisible() || await gone.isVisible(),
          `the server sends its gene card: ${await weapons.isVisible() ? await weapons.textContent() : 'it left first'}`);
    await page.keyboard.press('Escape');
    await card.waitFor({ state: 'hidden', timeout: 5000 });
    check(true, 'Escape closes the profile');
    await page.locator('[data-testid="look-at"][data-env="home"]').click();
    await worldIn(page, (w) => w.env === 'home', 'and back to the station', 30000);
  }
  // The Tactical look draws the same battle as outlines; then back to pixels.
  await page.getByTestId('tactical').click();
  await worldIn(page, (w) => w.tactical === true && w['tick-ms'] > 0, 'the Tactical look draws the battle as a display');
  await page.getByTestId('tactical').click();
  await worldIn(page, (w) => w.tactical === false, 'and Tactical again goes back to pixels');
  // Zoom out with the wheel.
  await page.evaluate(() => {
    const c = document.querySelector('[data-testid="stage"] canvas');
    const r = c.getBoundingClientRect();
    c.dispatchEvent(new WheelEvent('wheel', { deltaY: 2000, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, bubbles: true, cancelable: true }));
  });
  await page.waitForTimeout(300);
  check(await page.evaluate(() => gensymbiosis.ui.page.stage.debug().zoom < 0.7), 'the wheel zooms out');


  // The lab: pull organisms, put one on the bench, run the sandbox.
  await page.getByRole('tab', { name: 'Lab' }).click();
  const sample = page.getByRole('list', { name: 'Organisms pulled' });
  await sample.getByRole('button').first().waitFor({ timeout: 15000 });
  check(true, 'the lab pulls organisms from home');
  await sample.getByRole('button').first().click();
  await page.getByRole('table', { name: 'Genes' }).waitFor({ timeout: 10000 });
  check(true, 'and takes one apart into genes');
  const genomeMap = page.getByRole('group', { name: 'Genome map' });
  await genomeMap.getByRole('button').first().click();
  await page.getByRole('table', { name: 'Assembly and bytes' }).waitFor({ timeout: 5000 });
  check(true, 'and its genome map shows a gene as assembly beside bytes');
  await page.getByTestId('binding').waitFor({ timeout: 5000 });
  check(true, 'and shows how it binds the other side of the sample');
  await page.getByRole('button', { name: 'Read one instruction' }).click();
  await page.getByRole('button', { name: 'Read one instruction' }).click();
  await page.getByTestId('expression').waitFor({ timeout: 5000 });
  check(true, 'and the ribosome steps along it, one instruction at a time');
  await page.getByRole('button', { name: 'Listen' }).click();
  await page.getByRole('button', { name: 'Stop', exact: true }).waitFor({ timeout: 5000 });
  check(true, 'and plays its firmware as a tune');
  await page.getByRole('button', { name: 'Stop', exact: true }).click();
  await page.getByRole('button', { name: 'Try in sandbox' }).click();
  await page.locator('.lab-chart svg').waitFor({ timeout: 20000 });
  check(true, 'and runs it in the sandbox');
  await page.getByLabel('Classic virus').selectOption('dwarf');
  await page.getByText(/a classic virus: A castrator/).waitFor({ timeout: 10000 });
  check(true, 'and puts a classic virus on the bench');
  await page.getByRole('button', { name: 'Tree', exact: true }).click();
  await page.getByRole('group', { name: 'Family tree' }).waitFor({ timeout: 10000 });
  check(true, 'and draws the sample as a family tree');
  await page.getByRole('button', { name: 'List', exact: true }).click();

  // The monitoring centre: estimates per world, a controller to switch on,
  // and fog of war for the canvas page.
  await page.getByRole('tab', { name: 'Monitor' }).click();
  await page.locator('section.watch-env[data-env="home"]').waitFor({ timeout: 15000 });
  check(true, 'the monitor shows each world by its samples');
  await page.locator('section.watch-env[data-env="home"]').getByRole('button', { name: 'Deep scan' }).click();
  await page.getByText(/deep-scan home \(\d+ scanned/).first().waitFor({ timeout: 10000 });
  check(true, 'and a deep scan takes robots apart');
  await page.getByTestId('variety').getByText(/Responses keep pace|is outmatched/).waitFor({ timeout: 10000 });
  check(true, 'and keeps a variety ledger');
  await page.getByLabel('Controller mode').selectOption('rules');
  await page.getByRole('button', { name: 'Apply', exact: true }).click();
  await page.waitForFunction(() => document.querySelector('select[aria-label="Controller mode"]')?.value === 'rules', null, { timeout: 10000 });
  check(true, 'and takes a controller');
  await page.getByLabel('Leaky patches').click();
  await page.waitForFunction(() => document.querySelector('input[aria-label="Leaky patches"]')?.checked, null, { timeout: 10000 });
  await page.getByLabel('Leaky patches').click();
  await page.waitForFunction(() => !document.querySelector('input[aria-label="Leaky patches"]')?.checked, null, { timeout: 10000 });
  check(true, 'and patches can be leaky or blocking');
  await page.getByLabel('Awareness').click();
  await page.getByLabel('Worry threshold').waitFor({ timeout: 10000 });
  await page.getByLabel('Awareness').click();
  await page.waitForFunction(() => !document.querySelector('input[aria-label="Awareness"]')?.checked, null, { timeout: 10000 });
  check(true, 'and robots can be made aware');
  await page.getByLabel('Pain signal').click();
  await page.getByLabel('Pain jump').waitFor({ timeout: 10000 });
  await page.getByLabel('Escalate').click();
  await page.waitForFunction(() => document.querySelector('input[aria-label="Escalate"]')?.checked, null, { timeout: 10000 });
  await page.getByLabel('Escalate').click();
  await page.waitForFunction(() => !document.querySelector('input[aria-label="Escalate"]')?.checked, null, { timeout: 10000 });
  await page.getByLabel('Pain signal').click();
  await page.waitForFunction(() => !document.querySelector('input[aria-label="Pain signal"]')?.checked, null, { timeout: 10000 });
  check(true, 'and the pain signal can be switched on and off');
  await page.getByLabel('Random audits').click();
  await page.waitForFunction(() => document.querySelector('input[aria-label="Random audits"]')?.checked, null, { timeout: 10000 });
  await page.getByLabel('Random audits').click();
  await page.waitForFunction(() => !document.querySelector('input[aria-label="Random audits"]')?.checked, null, { timeout: 10000 });
  check(true, 'and random audits can be switched on and off');
  await page.getByLabel('Coordinate gates').click();
  await page.waitForFunction(() => document.querySelector('input[aria-label="Coordinate gates"]')?.checked, null, { timeout: 10000 });
  await page.getByLabel('Coordinate gates').click();
  await page.waitForFunction(() => !document.querySelector('input[aria-label="Coordinate gates"]')?.checked, null, { timeout: 10000 });
  check(true, 'and gate coordination can be switched on and off');
  await page.getByLabel('Ration doses').click();
  await page.waitForFunction(() => document.querySelector('input[aria-label="Ration doses"]')?.checked, null, { timeout: 10000 });
  await page.getByText(/allowances/).first().waitFor({ timeout: 10000 });
  await page.getByLabel('Ration doses').click();
  await page.waitForFunction(() => !document.querySelector('input[aria-label="Ration doses"]')?.checked, null, { timeout: 10000 });
  check(true, 'and the dose rationer can be switched on and off');
  await page.getByTestId('scoreboard').getByRole('cell', { name: 'off', exact: true }).waitFor({ timeout: 15000 });
  check(true, 'and the scoreboard keeps score for each setup');
  await page.getByLabel('Fog of war').click();
  await page.getByText('fog of war: pages see only estimates').waitFor({ timeout: 10000 });
  await page.getByRole('tab', { name: 'Galaxy' }).click();
  await page.getByRole('group', { name: 'Environments map' })
    .locator('[data-env="home"][aria-label*=": about"], [data-env="home"][aria-label*=": not sampled"]').waitFor({ timeout: 15000 });
  check(true, 'and the fog hides the true numbers on the Galaxy');
  await page.getByRole('tab', { name: 'Monitor' }).click();
  await page.getByLabel('Fog of war').click();
  await page.getByLabel('Controller mode').selectOption('off');
  await page.getByRole('button', { name: 'Apply', exact: true }).click();
  await page.getByText('pages see the truth').waitFor({ timeout: 10000 });
  await page.getByRole('tab', { name: 'Canvas' }).click();

  check(errors.length === 0, `no errors in the browser console${errors.length ? ': ' + errors.join(' | ') : ''}`);
} finally {
  await browser.close();
}
