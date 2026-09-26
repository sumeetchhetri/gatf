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
import { resolve } from 'node:path';

// Δ202: the Trace Viewer feature area end to end in the real SPA: open from Reports, load a bundle by file and by
// ?trace= URL, header facts, tabs, seeking from Events, the Network detail, the DOM stage, Close. Uses the checked-in
// frontend fixture (a format-2 trace with DOM snapshots and a HAR); no browser on the server side is needed.
const FIXTURE = resolve(__dirname, '../../frontend/src/trace/fixtures/dom-v2.trace.zip');

test.describe('Δ202 Trace Viewer', () => {
  test('Reports → Trace Viewer, load a bundle, read its tabs, seek, close', async ({ page }) => {
    const errors: string[] = [];
    page.on('pageerror', (e) => errors.push(e.message));
    await page.goto('/app/#/reports');
    await page.getByRole('button', { name: /Trace Viewer/ }).click();
    await expect(page).toHaveURL(/#\/viewer$/);
    await page.locator('.view-viewer input[type=file]').setInputFiles(FIXTURE);

    // header: the script name, run id, browser and protocol
    await expect(page.locator('.hdr-title-lg')).toContainText('fixture.sel');
    await expect(page.locator('.hdr-facts')).toContainText('chrome');
    await expect(page.locator('.hdr-facts')).toContainText('cdp');
    await expect(page.locator('.rec.on', { hasText: 'network' })).toBeVisible();

    // tabs: events (default), network enabled, CPU disabled for this bundle
    const tab = (n: string) => page.locator('.tabbar .tab', { hasText: new RegExp('^' + n) });
    await expect(tab('Events')).toHaveClass(/\bon\b/);
    await expect(tab('Network')).toBeEnabled();
    await expect(tab('CPU')).toBeDisabled();
    await expect(page.locator('.event-row')).toHaveCount(4);

    // a DOM-snapshot trace opens on the DOM stage; seeking to an action moves the playhead
    const clock = page.locator('.tl-controls .tl-time').first();
    await expect(clock).toHaveText('+00:00.000');
    await page.locator('.event-row', { hasText: 'click' }).click();
    await expect(clock).not.toHaveText('+00:00.000');

    // network: list, filter, detail with headers, close
    await tab('Network').click();
    await expect(page.locator('.net-list tbody tr').first()).toBeVisible();
    const total = await page.locator('.net-list tbody tr').count();
    await expect(page.locator('.net-toolbar')).toContainText(`${total}/${total} requests`);
    await page.locator('.net-list tbody tr').first().click();
    await expect(page.locator('.net-detail')).toBeVisible();
    await expect(page.locator('.net-detail .hdr-title', { hasText: 'Response body' })).toBeVisible();
    await page.locator('.net-detail .btn-x').click();
    await expect(page.locator('.net-detail')).toHaveCount(0);
    await page.getByPlaceholder('Filter URL…').fill('no-such-request-202');
    await expect(page.locator('.net-toolbar')).toContainText(`0/${total} requests`);

    // play runs to the end of this short trace and stops
    const span = (await page.locator('.tl-controls .tl-time.muted').textContent())!; // the trace's length
    await page.getByTitle('Play').click();
    await expect(clock).toHaveText('+' + span, { timeout: 5000 }); // ran to the end…
    await expect(page.getByTitle('Play')).toBeVisible(); // …and stopped

    await page.getByRole('button', { name: 'Close' }).click();
    await expect(page.getByText(/Drop a/)).toBeVisible();
    expect(errors).toEqual([]);
  });

  test('?trace= loads a bundle by URL; a URL that 404s says to drop the file instead', async ({ page }) => {
    // served by the test, so the spec does not depend on a run having produced a trace
    const zip = readFileSync(FIXTURE);
    await page.route('**/e2e-202/fixture-trace.zip', (r) => r.fulfill({ status: 200, contentType: 'application/zip', body: zip }));
    await page.route('**/e2e-202/missing-trace.zip', (r) => r.fulfill({ status: 404, body: 'nope' }));
    await page.goto('/app/?trace=' + encodeURIComponent('/e2e-202/fixture-trace.zip'));
    await expect(page.locator('.hdr-title-lg')).toContainText('fixture.sel');
    await expect(page.getByTestId('nav-reports')).toHaveClass(/\bon\b/);

    await page.goto('/app/?trace=' + encodeURIComponent('/e2e-202/missing-trace.zip'));
    await expect(page.locator('.dz-error')).toContainText('Could not fetch trace at /e2e-202/missing-trace.zip');
    await expect(page.locator('.dz-error')).toContainText('HTTP 404');
  });

  test('a file that is not a trace is refused with a message', async ({ page }) => {
    await page.goto('/app/#/viewer');
    await page.locator('.view-viewer input[type=file]').setInputFiles({ name: 'not-a-trace.zip', mimeType: 'application/zip', buffer: Buffer.from('plain text') });
    await expect(page.locator('.dz-error')).toContainText('Could not read this file as a GATF trace.zip');
  });

  test('a loaded trace survives a trip to another view', async ({ page }) => {
    await page.goto('/app/#/viewer');
    await page.locator('.view-viewer input[type=file]').setInputFiles(FIXTURE);
    await expect(page.locator('.hdr-title-lg')).toContainText('fixture.sel');
    await page.getByTestId('nav-config').click();
    await expect(page.getByRole('heading', { level: 2, name: 'Configuration' })).toBeVisible();
    await page.goBack();
    await expect(page.locator('.hdr-title-lg')).toContainText('fixture.sel');
  });
});
