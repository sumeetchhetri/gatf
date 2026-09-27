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
import { test, expect, type Page } from '@playwright/test';

// Δ202: a smoke per SPA route, against the live server and sample-project. Each route is opened by its deep link
// and from the nav, renders its own heading with the right nav tab lit, and throws no page error and no failed
// /api or legacy-handler call (5xx). Read-only: nothing is created, so the spec is serial-safe and re-runnable.

type Route = { hash: string; heading: RegExp | string; nav: string; via?: 'more' };
const ROUTES: Route[] = [
  { hash: '#/testfiles', heading: 'Test files', nav: 'testfiles' },
  { hash: '#/config', heading: 'Configuration', nav: 'config' },
  { hash: '#/execute', heading: 'Execute', nav: 'execute' },
  { hash: '#/reports', heading: 'Reports', nav: 'reports' },
  { hash: '#/import', heading: 'Import tests', nav: 'import', via: 'more' },
  { hash: '#/record', heading: 'Record a test', nav: 'record', via: 'more' },
  { hash: '#/crawl', heading: 'Crawl an app', nav: 'crawl', via: 'more' },
  { hash: '#/datasources', heading: 'Data Source Statistics', nav: 'datasources', via: 'more' },
  { hash: '#/integrations', heading: 'Integrations', nav: 'integrations', via: 'more' },
];

/** Collect uncaught page errors and server errors for the life of the page. */
function watch(page: Page) {
  const problems: string[] = [];
  page.on('pageerror', (e) => problems.push('pageerror: ' + e.message));
  page.on('response', (r) => {
    if (r.status() >= 500) problems.push(`HTTP ${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}`);
  });
  return problems;
}

test.describe('Δ202 every SPA route renders', () => {
  for (const r of ROUTES) {
    test(`deep link ${r.hash}`, async ({ page }) => {
      const problems = watch(page);
      await page.goto('/app/' + r.hash);
      await expect(page.getByRole('heading', { level: 2, name: r.heading, exact: true })).toBeVisible();
      if (r.via === 'more') await expect(page.getByRole('button', { name: /^More/ })).toHaveClass(/\bon\b/);
      else await expect(page.getByTestId('nav-' + r.nav)).toHaveClass(/\bon\b/);
      await expect(page.locator('.view-error')).toHaveCount(0);
      expect(problems).toEqual([]);
    });
  }

  test('the nav reaches every route and keeps the URL in step', async ({ page }) => {
    const problems = watch(page);
    await page.goto('/app/');
    await expect(page.getByRole('heading', { level: 2, name: 'Test files' })).toBeVisible();
    for (const r of ROUTES) {
      if (r.via === 'more') {
        await page.getByRole('button', { name: /^More/ }).click();
        await page.getByRole('menuitem').and(page.getByTestId('nav-' + r.nav)).click();
      } else {
        await page.getByTestId('nav-' + r.nav).click();
      }
      await expect(page.getByRole('heading', { level: 2, name: r.heading, exact: true })).toBeVisible();
      await expect(page).toHaveURL(new RegExp(r.hash.replace('/', '\\/') + '$'));
    }
    expect(problems).toEqual([]);
  });

  test('#/viewer opens the Trace Viewer framed under Reports; its back button returns to Reports', async ({ page }) => {
    const problems = watch(page);
    await page.goto('/app/#/viewer');
    await expect(page.getByText('Trace Viewer', { exact: true })).toBeVisible();
    await expect(page.getByText(/Drop a/)).toBeVisible();
    await expect(page.getByTestId('nav-reports')).toHaveClass(/\bon\b/);
    await page.locator('.viewer-topbar button').click();
    await expect(page.getByRole('heading', { level: 2, name: 'Reports' })).toBeVisible();
    await expect(page).toHaveURL(/#\/reports$/);
    expect(problems).toEqual([]);
  });

  test('?report= opens the report viewer; a report without a sidecar explains itself', async ({ page }) => {
    const problems = watch(page);
    await page.goto('/app/?report=' + encodeURIComponent('/reports/e2e-202-missing/index.data.json'));
    await expect(page.getByText(/Could not load report data/)).toBeVisible();
    await expect(page.getByRole('link', { name: /Legacy HTML/ })).toHaveAttribute('href', '/reports/e2e-202-missing/index.html');
    await page.getByRole('button', { name: /Reports/ }).first().click();
    await expect(page.getByRole('heading', { level: 2, name: 'Reports' })).toBeVisible();
    expect(problems.filter((p) => !p.includes('/reports/e2e-202-missing'))).toEqual([]);
  });

  test('an unknown hash falls back to Test Files', async ({ page }) => {
    await page.goto('/app/#/no-such-view');
    await expect(page.getByRole('heading', { level: 2, name: 'Test files' })).toBeVisible();
  });

  test('back/forward walk the route history', async ({ page }) => {
    await page.goto('/app/#/config');
    await page.getByTestId('nav-execute').click();
    await expect(page.getByRole('heading', { level: 2, name: 'Execute' })).toBeVisible();
    await page.goBack();
    await expect(page.getByRole('heading', { level: 2, name: 'Configuration' })).toBeVisible();
    await page.goForward();
    await expect(page.getByRole('heading', { level: 2, name: 'Execute' })).toBeVisible();
  });
});
