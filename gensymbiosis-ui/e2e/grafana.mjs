// A screenshot of the gensymbiosis dashboard in Grafana (grafana/otel-lgtm,
// see docker-compose.yml), for CI to keep. Usage:
//   GRAFANA_URL=http://127.0.0.1:3000 SHOTS=shots node e2e/grafana.mjs
// Logs in as admin/admin, the image's default, unless Grafana lets
// anonymous viewers in.
import { mkdirSync } from 'node:fs';
import { chromium } from 'playwright-core';

const base = process.env.GRAFANA_URL ?? 'http://127.0.0.1:3000';
const dir = process.env.SHOTS ?? 'shots';
mkdirSync(dir, { recursive: true });

const browser = await chromium.launch({ channel: 'chrome' });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  await page.goto(`${base}/login`);
  const user = page.getByRole('textbox', { name: /email or username/i });
  if (await user.isVisible().catch(() => false)) {
    await user.fill('admin');
    await page.getByLabel(/password/i).first().fill('admin');
    await page.getByRole('button', { name: /log in/i }).click();
    // A fresh Grafana asks for a new password; skip it.
    const skip = page.getByRole('button', { name: /skip/i });
    await skip.click({ timeout: 5000 }).catch(() => {});
  }
  await page.goto(`${base}/d/gensymbiosis/gensymbiosis?orgId=1&from=now-5m&to=now&kiosk`);
  await page.getByText('Infected robots, by world').waitFor({ timeout: 20000 });
  // Let the panels query and draw.
  await page.waitForTimeout(6000);
  await page.screenshot({ path: `${dir}/12-grafana-dashboard.png` });
  console.log('shot - 12-grafana-dashboard: the worlds and the API in Grafana, over OpenTelemetry');
} finally {
  await browser.close();
}
