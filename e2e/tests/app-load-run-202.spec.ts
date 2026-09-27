/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
import { test, expect } from '@playwright/test';
import { spawn, type ChildProcess } from 'node:child_process';
import { createServer } from 'node:net';
import { resolve } from 'node:path';

// Δ202: a load run end to end from the console: sample-project's load config (gatf-config-load.xml: 25 users,
// 30 s, against load-server/server.js on :8880) is picked in the config picker, tests/load/load-suite.xml runs from
// Execute (API), the live load panel fills, the run completes, and its Load report opens in the report viewer.
// The target server is started here (no dependencies) and stopped after. The spec is skipped when :8880 is taken,
// so a developer's own server is never hijacked. Serial: one run at a time on the one shared GATF server.
const LOAD_PORT = 8880;
const LOAD_CONFIG = 'gatf-config-load.xml';

const portFree = (port: number) =>
  new Promise<boolean>((res) => {
    const s = createServer();
    s.once('error', () => res(false));
    s.listen(port, '127.0.0.1', () => s.close(() => res(true)));
  });

test.describe('Δ202 load run', () => {
  let target: ChildProcess | null = null;

  test.beforeAll(async () => {
    test.skip(!(await portFree(LOAD_PORT)), `port ${LOAD_PORT} is in use (the load config targets it)`);
    target = spawn(process.execPath, [resolve(__dirname, '../../sample-project/load-server/server.js'), '--port', String(LOAD_PORT), '--quiet'], { stdio: 'ignore' });
    for (let i = 0; i < 50; i++) {
      try {
        if ((await fetch(`http://127.0.0.1:${LOAD_PORT}/health`)).ok) return;
      } catch {
        /* not up yet */
      }
      await new Promise((r) => setTimeout(r, 100));
    }
    throw new Error('load-server did not start');
  });
  test.afterAll(async ({ playwright, baseURL }) => {
    target?.kill();
    // leave the shared executor idle for the specs that follow: stop a run this spec may have left (a timeout
    // mid-run), then poll until the server stops answering "in progress"; a GET also consumes the "completed" flag,
    // so the next spec's PUT starts a fresh run instead of reading this one's result
    const rq = await playwright.request.newContext({ baseURL });
    const q = '/execute?pluginType=executor-api&config=' + LOAD_CONFIG;
    await rq.delete(q).catch(() => {});
    for (let i = 0; i < 30; i++) {
      const body = await rq.get(q).then((r) => r.text()).catch(() => '');
      if (!/in progress/i.test(body)) break;
      await new Promise((r) => setTimeout(r, 1000));
    }
    await rq.dispose();
  });

  test('pick the load config, run the load suite, watch it live, open its report', async ({ page }) => {
    test.setTimeout(240_000);
    await page.goto('/app/#/execute');
    // the picker lists the root gatf-config*.xml files; choosing one scopes runs and reports to it
    const picker = page.getByTitle('Active gatf-config for reports and runs');
    await expect(picker.locator('option', { hasText: LOAD_CONFIG })).toHaveCount(1);
    await picker.selectOption(LOAD_CONFIG);
    await expect(page.getByRole('heading', { level: 2, name: 'Execute' })).toBeVisible();

    await page.getByRole('button', { name: 'API', exact: true }).click();
    const suite = page.getByRole('checkbox', { name: /^Select .*load-suite\.xml$/ });
    await expect(suite).toBeVisible();
    await suite.check();
    await page.getByRole('button', { name: /^▶ Run/ }).click();

    // the in-progress polls carry live load samples
    await expect(page.locator('.load-live')).toBeVisible({ timeout: 60_000 });
    await expect(page.locator('.load-live h3')).toContainText(/\b[1-9]\d* samples?/, { timeout: 60_000 });
    await expect(page.locator('.exec-status')).toHaveText(/Execution completed/, { timeout: 180_000 });

    await page.getByRole('button', { name: 'Open Reports →' }).click();
    const loadRow = page.locator('tbody tr', { has: page.getByText('Load', { exact: true }) }).first();
    await expect(loadRow).toBeVisible();
    await loadRow.getByRole('button', { name: 'View' }).click();
    await expect(page.getByRole('heading', { level: 2, name: 'Load test report' })).toBeVisible();
    const card = (label: string) => page.locator('.vital-card', { has: page.locator('.vital-label', { hasText: label }) }).locator('.vital-val');
    await expect(card('Concurrent users')).not.toHaveText('0');
    await expect(card('Total tests')).not.toHaveText('0');
    // the active config lives in this test's browser context (localStorage), so later specs start on the default
  });
});
