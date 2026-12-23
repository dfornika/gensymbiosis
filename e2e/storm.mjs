// Plays Storm in a browser while steering it over MCP, as an agent would
// (gensymbiosis.cells.storm-link). Needs a running server with evolution
// on, no sign-in, and a built UI. Usage:
//   BASE_URL=http://127.0.0.1:8080 TOKEN=dev-token SHOTS=shots node e2e/storm.mjs
import assert from 'node:assert/strict';
import { mkdirSync } from 'node:fs';
import { chromium } from 'playwright-core';

const base = process.env.BASE_URL ?? 'http://127.0.0.1:8080';
const token = process.env.TOKEN ?? 'dev-token';
const dir = process.env.SHOTS ?? 'shots';
mkdirSync(dir, { recursive: true });

const tool = async (name, args = {}) => {
  const r = await fetch(`${base}/mcp`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: args } }),
  });
  const { result } = await r.json();
  assert.ok(result && !result.isError, `${name}: ${JSON.stringify(result)}`);
  return result.structuredContent;
};
const ok = (what) => console.log(`ok - ${what}`);

const browser = await chromium.launch({ channel: 'chrome' });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  await page.goto(`${base}/ui/index.html?view=storm`);
  await page.getByTestId('storm-go').click();
  await page.getByText('Say something').or(page.getByTestId('storm-say')).first().waitFor();
  const debug = () => page.evaluate(() => gensymbiosis.ui.storm.debug());

  let v = await tool('storm_act', { say: 'I can see you. Let me gather my cells.', wait: 3 });
  assert.equal(v.phase, 'playing');
  await page.getByText('I can see you.').waitFor();
  await page.getByText('An agent is steering the storm').waitFor();
  ok('the agent sees the run and its words reach the log');

  // the pilot types without flying, and the keys go back to the ship after
  const box = page.getByTestId('storm-say');
  // it may still be turning to where the cursor pressed the button
  let before;
  do { before = (await debug()).ship.heading; await page.waitForTimeout(150); } while ((await debug()).ship.heading !== before);
  await page.keyboard.press('t');
  await page.keyboard.type('adw is that all?');
  assert.equal((await debug()).ship.heading, before);
  const waiting = tool('storm_act', { wait: 15 });
  await page.keyboard.press('Enter');
  const t = Date.now();
  v = await waiting;
  assert.ok(Date.now() - t < 3000);
  assert.ok(v.news.some((n) => n.pilot_says === 'adw is that all?'));
  assert.equal(await box.inputValue(), '');
  assert.ok(!(await box.evaluate((el) => el === document.activeElement)));
  ok("the pilot's message ends the agent's wait");

  while ((await debug()).clock < 5.2) await page.waitForTimeout(200);
  v = await tool('storm_act', { weather: { kind: 'boulders', from: 'e' }, lure: { x: 0.12, y: 0.15 }, wait: 1 });
  console.log(JSON.stringify(v.done), JSON.stringify(v.forecast), JSON.stringify(v.lure));
  assert.ok(v.done.every((d) => d.ok));
  assert.equal(v.forecast.kind, 'boulders');
  await page.screenshot({ path: `${dir}/storm-lure.png` });
  ok('weather and a lure');

  let woke = false;
  for (let i = 0; i < 12 && !woke; i++) {
    v = await tool('storm_act', { wake: {}, wait: 1 });
    woke = v.done[0].ok;
    if (!woke) console.log(`  not yet: ${v.done[0].why}`);
  }
  assert.ok(woke, 'a clump woke');
  const id = v.hunters.at(-1).id;
  v = await tool('storm_act', { hunters: [{ id, how: 'flank', side: 'left', lead: true }], say: 'Awake. Coming round your left.', wait: 2.5 });
  assert.ok(v.done[0].ok);
  assert.equal(v.hunters.find((h) => h.id === id)?.order, 'flank');
  await page.screenshot({ path: `${dir}/storm-hunter.png` });
  ok('a hunter wakes and takes orders');

  await page.keyboard.press('p');
  await tool('storm_look');
  await page.setViewportSize({ width: 390, height: 800 });
  await page.waitForTimeout(300);
  await page.screenshot({ path: `${dir}/storm-portrait.png` });
  assert.deepEqual(errors, []);
  ok('no errors on the page');
} finally {
  await browser.close();
}
