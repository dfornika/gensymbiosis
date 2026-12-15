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
  await page.locator('[data-testid=stage] canvas').waitFor({ timeout: 15000 });
  await waitDrawn((n) => n === 180, 'the known-good program draws its 90 motes');
  check((await page.getByRole('slider', { name: 'Motes' }).inputValue()) === '90', 'its sliders come from the program');

  await page.locator('[data-testid=stage] canvas').click({ position: { x: 200, y: 200 } });
  await waitDrawn((n) => n > 180, 'a click on the canvas throws a burst of motes');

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
  await waitDrawn((n) => n === 180, 'Reset goes back to the known-good program');
  check((await page.getByRole('alert').count()) === 0, 'and clears the error');

  await page.getByRole('tab', { name: 'Workbench' }).click();

  // Type like a person, one key at a time, and read the box back.
  const name = page.getByLabel('Name');
  await name.pressSequentially('shout');
  check((await name.inputValue()) === 'shout', 'typing into the name box sticks');

  await page.getByLabel('Token').pressSequentially(token);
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
  await page.getByText('QUIET PLEASE').waitFor({ timeout: 15000 });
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
  await shapesIn(watcher, (n) => n === 180, 'a second page, without the token, watches');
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

  await page.getByRole('button', { name: 'Reset', exact: true }).click();
  await shapesIn(page, (n) => n === 180, 'Reset puts this page back');
  await shapesIn(watcher, (n) => n === 180, 'and the other page');
  await sliderIs(watcher, 'Motes', (v) => v === '90', 'and the echo loop has stopped');
  await page.waitForTimeout(2500);
  await sliderIs(page, 'Motes', (v) => v === '90', 'and stays stopped');

  check(errors.length === 0, `no errors in the browser console${errors.length ? ': ' + errors.join(' | ') : ''}`);
} finally {
  await browser.close();
}
