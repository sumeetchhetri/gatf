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
import { readFileSync } from 'node:fs';
import { clearFixtures, fileNode } from './helpers';

// Δ202: import and export through the console. Import: an importer's output is saved into the test-case directory,
// opens in Test Files, and a re-import under the same name replaces it. Export: the Reports
// "Test cases (xlsx)" button downloads the test-case workbook. Files are named b202-* so clearFixtures removes them.
const SAVED = 'b202-imported-curl.xml';

test.describe('Δ202 import → test files, export → workbook', () => {
  test.beforeAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    await clearFixtures(rq);
    await rq.dispose();
  });
  test.afterAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    await clearFixtures(rq);
    await rq.dispose();
  });

  test('a cURL import is saved, opens in Test Files as an API case, and a re-import replaces it', async ({ page, request }) => {
    await page.goto('/app/#/import');
    await page.locator('.seg-btn', { hasText: /^cURL$/ }).click();
    await page.getByPlaceholder(/output file name/).fill(SAVED);
    await page.locator('textarea.import-source').fill("curl -X POST 'https://api.example.test/v1/orders' -H 'content-type: application/json' --data '{\"sku\":\"A1\"}'");
    await page.getByRole('button', { name: 'Save to test files' }).click();
    await expect(page.locator('.import-saved')).toContainText(SAVED);

    // the server has the file, with the imported request in it
    const listing = (await (await request.get('/testcasefiles')).json()) as [string, string][];
    expect(listing.map(([p]) => p.replace(/\\/g, '/'))).toContain(SAVED);
    const xml = await (await request.get('/testcases?testcaseFileName=' + SAVED)).text();
    expect(xml).toContain('/v1/orders');

    await page.getByRole('button', { name: 'Open in Test Files →' }).click();
    await expect(page.getByRole('heading', { level: 2, name: 'Test files' })).toBeVisible();
    await (await fileNode(page, SAVED)).click();
    await expect(page.getByText('1 API test case(s)')).toBeVisible();
    await expect(page.locator('.tce td.mono', { hasText: '/v1/orders' }).first()).toBeVisible();

    // re-importing under the same name replaces the file (by design: an OpenAPI re-import reports drift and updates)
    await page.goto('/app/#/import');
    await page.locator('.seg-btn', { hasText: /^cURL$/ }).click();
    await page.getByPlaceholder(/output file name/).fill(SAVED);
    await page.locator('textarea.import-source').fill("curl 'https://api.example.test/v1/other'");
    await page.getByRole('button', { name: 'Save to test files' }).click();
    await expect(page.locator('.import-saved')).toContainText(SAVED);
    const after = await (await request.get('/testcases?testcaseFileName=' + SAVED)).text();
    expect(after).toContain('/v1/other');
    expect(after).not.toContain('/v1/orders');
  });

  test('Reports → "Test cases (xlsx)" downloads the workbook', async ({ page }) => {
    await page.goto('/app/#/reports');
    const [dl] = await Promise.all([page.waitForEvent('download'), page.getByRole('button', { name: /Test cases \(xlsx\)/ }).click()]);
    expect(dl.suggestedFilename()).toMatch(/\.xlsx$/);
    const bytes = readFileSync((await dl.path())!);
    expect(bytes.subarray(0, 2).toString('latin1')).toBe('PK'); // an OOXML zip
    expect(bytes.length).toBeGreaterThan(1000);
    await expect(page.getByText(/^Test cases: /)).toHaveCount(0); // no error note
  });

  test('the CSV export is a zip of the same documents', async ({ request }) => {
    const r = await request.get('/misc?action=testdocs&format=csv');
    expect(r.ok()).toBe(true);
    expect(r.headers()['content-disposition'] ?? '').toMatch(/\.zip"?$/);
    expect((await r.body()).subarray(0, 2).toString('latin1')).toBe('PK');
  });
});
