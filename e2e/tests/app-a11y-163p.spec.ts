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
import AxeBuilder from '@axe-core/playwright';
import { resolve } from 'node:path';
import { clearFixtures } from './helpers';

// Δ163p (a11y pass, 2026-11-02): every console view, dark and light, has no serious or critical WCAG 2.2 AA violation
// (axe-core). On the 5.0.1 build the same scan found ~2,500 failing nodes in 11 rules (unlabelled config fields,
// unnamed checkboxes and editor, tree roles, contrast of the light accent/green/muted text and dark primary buttons,
// no main landmark or h1). The snapshot iframes of the Trace Viewer are not scanned (sandboxed srcdoc).

const VIEWS: [string, (p: Page) => Promise<unknown>][] = [
  ['config', (p) => p.goto('/app/#/config')],
  ['test files + editor', async (p) => {
    await p.goto('/app/#/testfiles?path=ui/lib/auth.sel');
    await p.locator('.cm-content').waitFor();
  }],
  ['execute', (p) => p.goto('/app/#/execute')],
  ['reports', (p) => p.goto('/app/#/reports')],
  ['import', (p) => p.goto('/app/#/import')],
  ['record', (p) => p.goto('/app/#/record')],
  ['crawl', (p) => p.goto('/app/#/crawl')],
  ['data sources', (p) => p.goto('/app/#/datasources')],
  ['integrations', (p) => p.goto('/app/#/integrations')],
  ['trace viewer', async (p) => {
    await p.goto('/app/#/viewer');
    await p.locator('input[type=file]').first().setInputFiles(resolve(__dirname, '../../frontend/src/trace/fixtures/dom-v2.trace.zip'));
    await p.locator('.timeline, .tl-track').first().waitFor();
  }],
];

test.describe('Δ163p a11y: no serious or critical axe violations', () => {
  for (const scheme of ['dark', 'light'] as const) {
    test(`all views, ${scheme} theme`, async ({ browser }) => {
      test.setTimeout(240_000);
      const ctx = await browser.newContext({ colorScheme: scheme, viewport: { width: 1280, height: 900 } });
      const bad: string[] = [];
      for (const [name, go] of VIEWS) {
        const page = await ctx.newPage();
        await go(page);
        await page.waitForTimeout(500);
        const r = await new AxeBuilder({ page })
          .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'])
          .exclude('iframe')
          .options({ iframes: false })
          .analyze();
        for (const v of r.violations)
          if (v.impact === 'serious' || v.impact === 'critical')
            bad.push(`${name}: ${v.id} (${v.impact}) x${v.nodes.length} e.g. ${v.nodes[0].target.join(' ')}`);
        await page.close();
      }
      await ctx.close();
      expect(bad).toEqual([]);
    });
  }
});

test.describe('Δ163p a11y: keyboard', () => {
  test.afterAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    await clearFixtures(rq);
    await rq.dispose();
  });

  test('a file opens from the tree and a tab activates with the keyboard; the delete button is reachable', async ({ page }) => {
    await page.goto('/app/#/testfiles?path=ui/lib/auth.sel');
    await expect(page.locator('.tf-tab.on')).toContainText('auth.sel');
    // open a second file from the tree with Enter (base: rows were mouse-only divs)
    const row = page.locator('.tf-node.tf-file[title="ui/lib/nav.sel"]');
    await row.focus();
    await expect(row).toBeFocused();
    await expect(row.locator('.tf-del')).toBeVisible(); // hover-only before: invisible and out of the tab order
    await page.keyboard.press('Enter');
    await expect(page.locator('.tf-tab.on')).toContainText('nav.sel');
    // back to the first tab with Space
    const tab = page.locator('.tf-tab', { hasText: 'auth.sel' });
    await tab.focus();
    await page.keyboard.press(' ');
    await expect(page.locator('.tf-tab.on')).toContainText('auth.sel');
    // the editor and the config fields have accessible names
    await expect(page.getByRole('textbox', { name: /seleasy script ui\/lib\/auth\.sel/ })).toBeVisible();
    await page.goto('/app/#/config');
    const fields = page.locator('.sf-input');
    await expect(fields.first()).toBeVisible();
    for (const i of [0, 1, 2]) await expect(fields.nth(i)).toHaveAccessibleName(/\S/); // base: no name (the label was not tied to it)
  });
});
