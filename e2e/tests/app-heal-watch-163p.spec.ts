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
import { test, expect, type APIRequestContext, type Page } from '@playwright/test';
import { clearFixtures, HAS_BROWSER, HEAL_PAGE } from './helpers';

// Δ163p: "Heal last failure" (Δ150) and Watch (Δ142) end to end on the real server, from the editor toolbar.
//  Heal: no run yet -> an actionable message with "Run it now"; run (fails on a broken locator, trace kept by the
//        retain-on-failure default) -> Heal -> a deterministic proposal -> Accept -> the file is fixed -> run again: green.
//  Watch: Watch runs the script beside the editor; a save re-runs it.

const PAGE = HEAL_PAGE; // a data: URL: works with a local browser, a Grid or Docker
const BROKEN = `open chrome\ngoto ${PAGE}\n??3 id@place-order click\n??5 css@"#done"\n`;
const GOOD = `open chrome\ngoto ${PAGE}\n??3 testid@place-order click\n??5 css@"#done"\n`;

async function putFile(request: APIRequestContext, path: string, body: string) {
  await request.post('/testcasefiles?testcaseFileName=' + path);
  await request.post('/testcases?testcaseFileName=' + path, { headers: { 'Content-Type': 'text/plain' }, data: body });
}

/** The status column of the newest selenium report run's row for `script` ("SUCCESS" / "FAILED" ...). */
async function latestStatus(request: APIRequestContext, script: string) {
  const paths = (await (await request.get('/reports?action=paths&type=sel')).json()) as { paths: Record<string, unknown>[] };
  const run = Object.keys(paths.paths[0])[0];
  const fin = (await (await request.get(`/reports/${run}/selenium-index.data.json`)).json()) as { indexes: { local: Record<string, string> } };
  const idx = (await (await request.get(`/reports/${run}/${Object.values(fin.indexes.local)[0].replace(/\.html$/, '.data.json')}`)).json()) as {
    testsMap: { local: Record<string, Record<string, string[][]>>[] };
  };
  return { run, status: Object.values(idx.testsMap.local[0][script])[0][0][2] };
}

async function runFromToolbar(page: Page, button: string) {
  const done = page.waitForResponse((r) => r.url().includes('action=playTest'), { timeout: 150_000 });
  await page.locator('.tf-content-head').getByRole('button', { name: button }).click();
  await done;
  await expect(page.locator('.exec-status')).toContainText(/Run complete|Run failed/, { timeout: 30_000 });
}

test.describe('Δ163p Heal + Watch from the editor (needs a browser)', () => {
  test.skip(!HAS_BROWSER, 'set GATF_SELENIUM_GRID or GATF_E2E_CHROMEDRIVER');
  test.describe.configure({ mode: 'serial' });
  let saved: Record<string, unknown> | null = null;

  test.beforeAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    await clearFixtures(rq);
    saved = (await (await rq.get('/configure?configType=executor')).json()) as Record<string, unknown>;
    const c = { ...saved };
    delete c.traceMode; // the default: retain-on-failure (Δ163o)
    c.enableTrace = false;
    c.traceVideo = false;
    expect((await rq.post('/configure?configType=executor', { data: c })).ok()).toBe(true);
    await rq.dispose();
  });
  test.afterAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    if (saved) await rq.post('/configure?configType=executor', { data: saved });
    await clearFixtures(rq);
    await rq.dispose();
  });

  test('Heal: no run -> actionable; run fails -> Heal proposes -> Accept writes -> re-run is green', async ({ page, request }) => {
    test.setTimeout(420_000);
    await page.setViewportSize({ width: 1280, height: 900 });
    // a fresh name: on a reused server the reports directory still holds earlier runs' traces (heal looks there)
    const F = `hc-heal-${Date.now()}.sel`;
    await putFile(request, F, BROKEN);
    await page.goto('/app/#/testfiles?path=' + F);
    await expect(page.locator('.cm-content')).toContainText('id@place-order');
    const head = page.locator('.tf-content-head');

    // 1. nothing to heal yet: the message says what is needed and offers the run
    await head.getByRole('button', { name: '🩹 Heal' }).click();
    await expect(page.locator('.heal-bar')).toContainText('no failing traced run of ' + F);
    await expect(page.getByTestId('heal-hint')).toContainText('retain-on-failure');
    const done1 = page.waitForResponse((r) => r.url().includes('action=playTest'), { timeout: 150_000 });
    await page.getByRole('button', { name: '▶ Run it now' }).click();
    await done1;
    await expect(page.locator('.exec-status')).toContainText(/Run complete|Run failed/, { timeout: 30_000 });
    expect((await latestStatus(request, F)).status).toBe('FAILED');
    await page.getByRole('button', { name: 'Back to editor' }).click();

    // 2. Heal: the failing step and a deterministic proposal, nothing written yet
    await head.getByRole('button', { name: '🩹 Heal' }).click();
    const prop = page.getByTestId('heal-prop-1');
    // a failure here names what the Heal bar said instead of only "not visible"
    await expect
      .poll(async () => ((await prop.count()) > 0 ? 'proposal' : (await page.locator('.heal-bar').innerText().catch(() => '(no heal bar)'))), {
        timeout: 30_000,
        message: 'Heal shows proposal #1 (else: the Heal bar text)',
      })
      .toBe('proposal');
    await expect(prop).toBeVisible();
    await expect(page.locator('.heal-bar')).toContainText('line 3');
    await expect(prop).toContainText('deterministic');
    await expect(prop.locator('.heal-row-add')).toContainText('testid@place-order');
    expect(await (await request.get('/testcases?testcaseFileName=' + F)).text()).toBe(BROKEN);

    // 3. Accept: the server validates and writes; the editor shows the new text
    await prop.getByRole('button', { name: 'Accept' }).click();
    await expect(page.locator('.heal-bar')).toContainText('Applied proposal #1 to line 3');
    await expect(page.locator('.cm-content')).toContainText('??3 testid@place-order click');
    expect(await (await request.get('/testcases?testcaseFileName=' + F)).text()).toBe(GOOD);

    // 4. re-run: green
    const before = (await latestStatus(request, F)).run;
    await runFromToolbar(page, '▶ Run');
    const after = await latestStatus(request, F);
    expect(after.run).not.toBe(before);
    expect(after.status).toBe('SUCCESS');
  });

  test('Watch: runs beside the editor, and every save re-runs it', async ({ page, request }) => {
    test.setTimeout(420_000);
    await page.setViewportSize({ width: 1280, height: 900 });
    await putFile(request, 'hc-watch.sel', GOOD);
    await page.goto('/app/#/testfiles?path=hc-watch.sel');
    await expect(page.locator('.cm-content')).toContainText('testid@place-order');
    const runs: string[] = [];
    page.on('response', (r) => r.url().includes('action=playTest') && runs.push(r.url()));

    const first = page.waitForResponse((r) => r.url().includes('action=playTest'), { timeout: 150_000 });
    await page.locator('.tf-content-head').getByRole('button', { name: '👁 Watch' }).click();
    await expect(page.locator('.tf-content-head').getByRole('button', { name: '👁 Watching' })).toBeVisible();
    await expect(page.locator('.tf-watch-run .exec-status')).toBeVisible(); // the runner sits beside the editor
    const edBox = (await page.locator('.cm-editor').boundingBox())!;
    const runBox = (await page.locator('.tf-watch-run').boundingBox())!;
    expect(runBox.x).toBeGreaterThan(edBox.x + edBox.width - 2);
    await first;
    await expect(page.locator('.tf-watch-run .exec-status')).toContainText('Run complete', { timeout: 30_000 });
    const r1 = await latestStatus(request, 'hc-watch.sel');
    expect(r1.status).toBe('SUCCESS');

    // edit + save -> a second run, without pressing Run
    await page.locator('.cm-content').click();
    await page.keyboard.press('ControlOrMeta+End');
    await page.keyboard.type('// watched edit');
    const second = page.waitForResponse((r) => r.url().includes('action=playTest'), { timeout: 150_000 });
    await page.keyboard.press('ControlOrMeta+s');
    await expect(page.locator('.cfg-ok')).toContainText('saved', { timeout: 120_000 });
    await second;
    await expect(page.locator('.tf-watch-run .exec-status')).toContainText('Run complete', { timeout: 30_000 });
    const r2 = await latestStatus(request, 'hc-watch.sel');
    expect(r2.run).not.toBe(r1.run);
    expect(r2.status).toBe('SUCCESS');
    expect(runs.length).toBe(2);

    // stop watching: the runner goes, a save no longer runs
    await page.locator('.tf-content-head').getByRole('button', { name: '👁 Watching' }).click();
    await expect(page.locator('.tf-watch-run')).toHaveCount(0);
    await page.locator('.cm-content').click();
    await page.keyboard.press('ControlOrMeta+End');
    await page.keyboard.type('// unwatched');
    const save = page.getByRole('button', { name: 'Save', exact: true });
    await expect(save).toBeEnabled();
    const saved = page.waitForResponse((r) => r.url().includes('/testcases?') && r.request().method() === 'POST', { timeout: 120_000 });
    await save.click();
    expect((await saved).ok()).toBe(true);
    await expect.poll(async () => (await request.get('/testcases?testcaseFileName=hc-watch.sel')).text()).toContain('// unwatched');
    await page.waitForTimeout(3000);
    expect(runs.length).toBe(2); // no third run
  });
});
