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

  check(errors.length === 0, `no errors in the browser console${errors.length ? ': ' + errors.join(' | ') : ''}`);
} finally {
  await browser.close();
}
