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
try {
  const page = await browser.newPage();
  page.on('pageerror', (e) => errors.push(e.message));
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });

  await page.goto(`${base}/ui/`);
  await page.getByText('● live').waitFor({ timeout: 45000 });
  check(true, 'page loads and the change feed is live');

  // The canvas page: the known-good program runs, draws, and can be rewritten.
  const drawn = () => page.evaluate(() => gensymbiosis.ui.page.stage.debug().shapes);
  const waitDrawn = (pred, what) =>
    page.waitForFunction(`(${pred.toString()})(gensymbiosis.ui.page.stage.debug().shapes)`, null, { timeout: 15000 })
      .then(() => check(true, what));
  // The world: {motes, organisms, portals, where: {id: [x, y]}, thrown, emerged, shapes}.
  const worldIn = (p, pred, what, timeout = 15000) =>
    p.waitForFunction(`(${pred.toString()})(gensymbiosis.ui.page.stage.debug())`, null, { timeout })
      .then(() => check(true, what));
  const knownGood = (w) => w.portals === 2 && (w.motes - w.organisms) >= 80 && (w.motes - w.organisms) <= 100 && w.shapes > 150;
  await page.locator('[data-testid=stage] canvas').waitFor({ timeout: 15000 });
  await worldIn(page, knownGood, 'the known-good program draws its two portals and about 90 motes');
  check((await page.getByRole('slider', { name: 'Motes' }).inputValue()) === '90', 'its sliders come from the program');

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
  await worldIn(page, (w) => w.motes > 96, 'a click on the canvas throws a burst of motes');

  await page.getByRole('button', { name: 'Code', exact: true }).click();
  await page.getByRole('tab', { name: 'draw', exact: true }).click();
  const code = page.locator('.cm-content');
  await code.click();
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.type('(defn draw [db {:keys [width height]}] [{:shape :rect :x 0 :y 0 :w width :h height :color 0x224466}])');
  await page.keyboard.press('ControlOrMeta+Enter');
  await waitDrawn((n) => n === 1, 'new code in the code view runs at once');

  await code.click();
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.type('(defn draw [db frame] (throw (ex-info "boom" {})))');
  await page.getByRole('button', { name: 'Apply', exact: true }).click();
  await page.getByRole('alert').getByText(/boom/).waitFor({ timeout: 15000 });
  await waitDrawn((n) => n === 1, 'code that throws shows its error and the last good code keeps running');

  await page.getByRole('button', { name: 'Reset', exact: true }).click();
  await worldIn(page, knownGood, 'Reset goes back to the known-good program');
  check((await page.getByRole('alert').count()) === 0, 'and clears the error');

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
  watcher.on('pageerror', (e) => errors.push(`watcher: ${e.message}`));
  await watcher.goto(`${base}/ui/`);
  await watcher.getByTestId('link').getByText(/watching/).waitFor({ timeout: 45000 });
  const shapesIn = (p, pred, what) =>
    p.waitForFunction(`(${pred.toString()})(gensymbiosis.ui.page.stage.debug().shapes)`, null, { timeout: 15000 })
      .then(() => check(true, what));
  await worldIn(watcher, knownGood, 'a second page, without the token, watches');

  // The Environments panel: every world on the server, and which one the
  // canvas shows. With the token, the canvas can be pointed at another.
  const envMap = (p) => p.getByRole('group', { name: 'Environments map' });
  await envMap(page).getByRole('button').nth(2).waitFor({ timeout: 15000 });
  check((await envMap(page).getByRole('button').count()) === 3, 'the Environments panel shows home and the two starters');
  check((await page.getByTestId('canvas-env').textContent()) === 'the canvas shows home', 'and says the canvas shows home');
  await envMap(page).getByRole('button', { name: /^marsh:/ }).click();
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
  await envMap(page).getByRole('button', { name: /^highlands:/ }).click();
  await page.getByTestId('environment-detail').getByTestId('genetic-code').getByText('Genetic code: ochre', { exact: false }).waitFor({ timeout: 5000 });
  check(true, 'the highlands read with their own genetic code');
  await page.getByTestId('environment-detail').getByTestId('rewards').getByText('Pays for sums: sum 2', { exact: false }).waitFor({ timeout: 5000 });
  check(true, 'and pay for sums');
  await envMap(page).getByRole('button', { name: /^marsh:/ }).click();
  await page.getByTestId('environment-detail').getByText('Crowded and wet', { exact: false }).waitFor({ timeout: 5000 });
  check(await watcher.getByRole('button', { name: 'Show on canvas' }).count() === 0
        || await watcher.getByRole('button', { name: 'Show on canvas' }).isDisabled(),
        'without the token, Show on canvas is off');
  await page.getByRole('button', { name: 'Show on canvas' }).click();
  await watcher.getByTestId('canvas-env').getByText('the canvas shows marsh').waitFor({ timeout: 10000 });
  check(true, 'Show on canvas points every page at marsh');
  const envs = await (await fetch(`${base}/api/environments`, { headers: { accept: 'application/json' } })).json();
  check(envs.canvas === 'marsh', 'and the server agrees');
  await envMap(page).getByRole('button', { name: /^home:/ }).click();
  await page.getByRole('button', { name: 'Show on canvas' }).click();
  await page.getByTestId('canvas-env').getByText('the canvas shows home').waitFor({ timeout: 10000 });
  check(true, 'and back to home');
  await page.getByRole('button', { name: 'Environments', exact: true }).click();
  check((await envMap(page).count()) === 0, 'the Environments button hides the panel');
  await page.getByRole('button', { name: 'Environments', exact: true }).click();
  await envMap(page).waitFor({ timeout: 5000 });
  const slider = (p, label) => p.getByRole('slider', { name: label });
  const sliderIs = async (p, label, pred, what) => {
    for (let i = 0; i < 60; i++) {
      if (pred(await slider(p, label).inputValue())) return check(true, what);
      await p.waitForTimeout(250);
    }
    check(false, `${what} (${label} is ${await slider(p, label).inputValue()})`);
  };

  await page.getByRole('tab', { name: 'server', exact: true }).click();
  const serverCode = page.locator('.server-pane .cm-content');
  const console_ = page.getByRole('log', { name: 'Console' });
  await serverCode.click();
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.type('(+ 1 2)');
  await page.keyboard.press('ControlOrMeta+Enter');
  await console_.locator('.entry.value pre', { hasText: /^3$/ }).waitFor({ timeout: 15000 });
  check(true, 'code typed in the server tab runs on the server');

  // One form at a time, as CIDER does.
  await serverCode.click();
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.type('(+ 1 4)\n(* 6 7)\n(inc 99)');
  await page.keyboard.press('ControlOrMeta+Enter');
  await console_.locator('.entry.value pre', { hasText: /^100$/ }).waitFor({ timeout: 15000 });
  check(true, 'Ctrl/Cmd-Enter sends the form at the cursor');
  await page.keyboard.press('ControlOrMeta+Home');
  await page.keyboard.press('ArrowRight');
  await page.keyboard.press('ControlOrMeta+Enter');
  await console_.locator('.entry.value pre', { hasText: /^5$/ }).waitFor({ timeout: 15000 });
  check(true, 'and only that form, wherever the cursor is in it');
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('End');
  await page.keyboard.press('Control+c');
  await page.keyboard.press('Control+e');
  await console_.locator('.entry.value pre', { hasText: /^42$/ }).waitFor({ timeout: 15000 });
  check(true, 'C-c C-e sends the form before the cursor');

  await page.getByRole('button', { name: 'Help', exact: true }).click();
  await console_.locator('.entry', { hasText: 'census' }).first().waitFor({ timeout: 15000 });
  check(true, 'Help lists the server helpers');
  const helpLines = (await console_.locator('.entry.value pre', { hasText: 'census' }).last().innerText()).split('\n').length;
  check(helpLines > 20, `and pretty-prints them, one to a line (${helpLines} lines)`);

  await serverCode.click();
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.type('(page-eval! "(page/set-setting! :hue 330)")');
  await page.getByRole('button', { name: 'Send to server' }).click();
  await sliderIs(page, 'Hue', (v) => v === '330', 'the server sends code back, and this page runs it');
  await sliderIs(watcher, 'Hue', (v) => v === '330', 'and so does every other open page');

  await page.getByLabel('Examples').selectOption({ label: 'Echo: a feedback loop' });
  await page.getByRole('button', { name: 'Send to server' }).click();
  await sliderIs(page, 'Motes', (v) => v !== '90', 'the echo loop goes round: the page reports, the server answers');

  await page.getByRole('tab', { name: 'draw', exact: true }).click();
  await code.click();
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.type('(defn draw [db {:keys [width height]}] [{:shape :rect :x 0 :y 0 :w width :h height :color 0x442266}])');
  await page.keyboard.press('ControlOrMeta+Enter');
  await shapesIn(page, (n) => n === 1, 'an edit with the token runs here');
  await shapesIn(watcher, (n) => n === 1, 'and reaches the other page');

  // Portals. Motes that drift into a ring go to the server and come back out.
  await worldIn(page, (w) => w.thrown > 0, 'motes fall into portals on their own', 45000);
  await worldIn(page, (w) => w.emerged > 0, 'and come back out of them, through the server', 30000);
  await worldIn(watcher, (w) => w.emerged > 0, 'in every open page');
  // Hosts and viruses from the server's world come out of portals too.
  await worldIn(page, (w) => w.organisms > 0, "hosts and viruses come out of portals from the server's world", 45000);
  await worldIn(watcher, (w) => w.census, "and the server's census reaches the pages, for the chart");
  // Clicking a robot opens its profile card, with a name from its genome.
  await worldIn(page, (w) => w.robots.length > 0, 'robots are on the canvas', 60000);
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
    const name = await card.getByRole('heading').textContent();
    check(/^[A-Z][a-z]+$/.test(name), `and it has a name (${name})`);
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
    await page.keyboard.press('Escape');
    await card.waitFor({ state: 'hidden', timeout: 5000 });
    check(true, 'Escape closes the profile');
  }
  await page.waitForTimeout(3000);
  for (const [name, p] of [['this page', page], ['the other page', watcher]]) {
    const cellErrors = await p.evaluate(() => Array.from(gensymbiosis.ui.page.stage.debug().errors));
    check(cellErrors.length === 0, `and run there without errors on ${name}${cellErrors.length ? ': ' + cellErrors.join(' | ') : ''}`);
  }

  await page.getByRole('tab', { name: 'portal list', exact: true }).click();
  await page.getByLabel('Portal kind').selectOption('split');
  await page.getByRole('button', { name: 'Add portal' }).click();
  await worldIn(page, (w) => w.portals === 3, 'Add portal puts a new portal on the canvas');
  await worldIn(watcher, (w) => w.portals === 3, 'and on the other page');
  await page.getByLabel('p1 leads to').selectOption('p3');
  let linked = false;
  for (let i = 0; i < 30 && !linked; i++) {
    const { portals } = await (await fetch(`${base}/api/portals`, { headers: { accept: 'application/json' } })).json();
    linked = portals.includes(':to "p3"') && (await page.getByLabel('p1 leads to').inputValue()) === 'p3';
    if (!linked) await page.waitForTimeout(500);
  }
  check(linked, 'one portal can lead into another');
  await page.getByRole('button', { name: 'Remove p3' }).click();
  await worldIn(watcher, (w) => w.portals === 2, 'and portals can be removed');

  // Drag p1's ring across the canvas; the other page sees it move.
  const canvas = page.locator('[data-testid=stage] canvas');
  const box = await canvas.boundingBox();
  // The world is bigger than the canvas; zoom all the way out so the whole
  // of it, p1 included, is in view.
  await page.evaluate(() => {
    const c = document.querySelector('[data-testid="stage"] canvas');
    const r = c.getBoundingClientRect();
    c.dispatchEvent(new WheelEvent('wheel', { deltaY: 2000, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, bubbles: true, cancelable: true }));
  });
  await page.waitForTimeout(300);
  check(await page.evaluate(() => gensymbiosis.ui.page.stage.debug().zoom < 0.7), 'the wheel zooms out');
  const [px, py] = await page.evaluate(() => gensymbiosis.ui.page.stage.debug().screen.where.p1);
  await page.mouse.move(box.x + px * box.width, box.y + py * box.height);
  await page.mouse.down();
  await page.mouse.move(box.x + 0.5 * box.width, box.y + 0.5 * box.height, { steps: 8 });
  await page.mouse.up();
  await worldIn(watcher, (w) => Math.abs(w.where.p1[0] - 0.5) < 0.05, 'dragging a portal moves it in every page');

  await page.getByRole('button', { name: 'Reset', exact: true }).click();
  await worldIn(page, knownGood, 'Reset puts this page back');
  await worldIn(watcher, (w) => w.portals === 2 && w.shapes > 150 && Math.abs(w.where.p1[0] - 0.22) < 0.01, 'and the other page, portals too');
  await sliderIs(watcher, 'Motes', (v) => v === '90', 'and the echo loop has stopped');
  await page.waitForTimeout(2500);
  await sliderIs(page, 'Motes', (v) => v === '90', 'and stays stopped');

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
  await page.getByRole('region', { name: 'Surveillance of home' }).waitFor({ timeout: 15000 });
  check(true, 'the monitor shows each world by its samples');
  await page.getByRole('region', { name: 'Surveillance of home' }).getByRole('button', { name: 'Deep scan' }).click();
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
  await page.getByRole('tab', { name: 'Canvas' }).click();
  await page.getByRole('group', { name: 'Environments map' })
    .getByRole('button', { name: /^home: (about|not sampled)/ }).waitFor({ timeout: 15000 });
  check(true, 'and the fog hides the true numbers on the canvas page');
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
