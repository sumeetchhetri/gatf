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
import { test, expect, type APIRequestContext, type Page, type Route } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';
import { clearFixtures } from './helpers';

// Δ244a: the console bugs testers hit on 2026-12-08/09 (Windows, dark theme), in a real browser. No Selenium browser
// is needed: the files are written with the raw upload, and the run's answers (playTest, pausedLineNo, the report
// sidecars) are served by page.route, as Δ244b's server would send them.
//  2. the search panel in dark mode: grey on grey. Every text in it must reach 4.5:1, in both themes.
//  3. "Open in new tab ↗" / "Open Reports →" twice at the end of a run.
//  5. the run's report reprinted the whole script; now the failing line with 3 lines around it, or nothing on success.
//  6. the file list widened on hover; now a toolbar toggle, remembered.
//  7. the failure row only went back to the editor; now it opens the failing line, lit.
// The unit side of every item is frontend/src/bugfixes244a.test.tsx.

const uniq = () => `${Date.now()}-${Math.floor(Math.random() * 1e6)}`;

async function upload(request: APIRequestContext, path: string, body: string) {
  const r = await request.post(`/testcasefiles?testcaseFileName=${encodeURIComponent(path)}&upload=true&overwrite=true`, {
    headers: { 'Content-Type': 'application/octet-stream' },
    data: Buffer.from(body, 'utf8'),
  });
  expect(r.ok(), await r.text()).toBe(true);
}

async function open(page: Page, path: string, theme: 'dark' | 'light' = 'dark') {
  await page.addInitScript((t) => sessionStorage.setItem('theme', t), theme);
  await page.setViewportSize({ width: 1400, height: 900 });
  await page.goto('/app/#/testfiles?path=' + encodeURIComponent(path));
  await expect(page.locator('.tf-tab.on .tf-tab-name', { hasText: path.split('/').pop()! })).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('data-theme', theme);
}

const SCRIPT = Array.from({ length: 40 }, (_, i) => (i === 19 ? 'click id@fails-here-244' : `click id@step${i + 1}`)).join('\n') + '\n';

/** Serves a finished run: playTest answers `answer`, the report sidecars come from `reports` (by path). */
async function fakeRun(page: Page, answer: Record<string, unknown>, reports: Record<string, unknown>) {
  await page.route(/\/reports\?action=pausedLineNo/, (r: Route) => r.fulfill({ json: { running: false, phase: 'report' } }));
  await page.route(/\/reports\?action=playTest/, async (r: Route) => {
    await new Promise((res) => setTimeout(res, 300));
    await r.fulfill({ json: answer });
  });
  await page.route(/\/reports\/run244\/.*\.data\.json/, (r: Route) => {
    const p = new URL(r.request().url()).pathname;
    return p in reports ? r.fulfill({ json: reports[p] }) : r.fulfill({ status: 404, body: 'no' });
  });
}

const selTest = (file: string, status: boolean) => ({
  type: 'selenium-test', selFileName: file, selCode: SCRIPT + '// WHOLE-SCRIPT-244', javaFileName: 'X.java', javaCode: 'class X {}',
  logs: '', status, tracePath: null,
});
const reportsFor = (file: string, status: boolean) => ({
  '/reports/run244/main.data.json': selTest(file, status),
  '/reports/run244/selenium-index.data.json': { type: 'selenium-final', sessionId: 1, attempt: 0, dt: '', indexes: { local: { '1': 'R-1-selenium-index.html' } } },
  '/reports/run244/R-1-selenium-index.data.json': {
    type: 'selenium-summary', sessionId: 1, attempt: 0,
    testsMap: { local: [{ [file]: { 'chrome-0': [
      ['-', 'a.html', status ? 'SUCCESS' : 'FAILED', '', '7.5s'],
      ['one (1)', 'b.html', 'SUCCESS', '', '1.0s'],
      ['two (1)', 'c.html', status ? 'SUCCESS' : 'FAILED', status ? '' : 'empty String', '2.0s'],
      ['three (1)', 'd.html', 'UNKNOWN', '', ''],
    ] } }] },
  },
});
const LINKS = { report: '/reports/run244/main.html', reportIndex: '/reports/run244/selenium-index.html' };

/** WCAG contrast of every text in `root` (text nodes, and the value of text inputs) against its painted background. */
async function contrasts(page: Page, root: string) {
  return page.locator(root).evaluate((rootEl) => {
    const parse = (c: string): number[] => {
      const m = /rgba?\(([^)]+)\)/.exec(c);
      if (!m) return [0, 0, 0, 0];
      const p = m[1].split(/[\s,/]+/).filter(Boolean).map(Number);
      return [p[0], p[1], p[2], p.length > 3 ? p[3] : 1];
    };
    const over = (top: number[], bottom: number[]) => {
      const a = top[3];
      return [0, 1, 2].map((i) => top[i] * a + bottom[i] * (1 - a)).concat(1);
    };
    const bgOf = (el: Element | null): number[] => {
      const layers: number[][] = [];
      for (let e = el; e; e = e.parentElement) {
        const c = parse(getComputedStyle(e).backgroundColor);
        if (c[3] > 0) layers.push(c);
        if (c[3] >= 1) break;
      }
      let col = [255, 255, 255, 1];
      for (let i = layers.length - 1; i >= 0; i--) col = over(layers[i], col);
      return col;
    };
    const lum = (c: number[]) => {
      const f = (v: number) => {
        const s = v / 255;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
      };
      return 0.2126 * f(c[0]) + 0.7152 * f(c[1]) + 0.0722 * f(c[2]);
    };
    const ratio = (a: number[], b: number[]) => {
      const [x, y] = [lum(a), lum(b)].sort((p, q) => q - p);
      return (x + 0.05) / (y + 0.05);
    };
    const out: { text: string; ratio: number; fg: string; bg: number[] }[] = [];
    const visit = (el: Element) => {
      const st = getComputedStyle(el);
      if (st.display === 'none' || st.visibility === 'hidden') return;
      const own = Array.from(el.childNodes).filter((n) => n.nodeType === 3).map((n) => n.textContent || '').join('').trim();
      const val = el instanceof HTMLInputElement && (el.type === 'text' || el.type === 'search' || !el.type) ? el.value : '';
      const text = own || val;
      if (text) {
        const bg = bgOf(el);
        const fg = over(parse(st.color), bg);
        out.push({ text, ratio: Math.round(ratio(fg, bg) * 100) / 100, fg: st.color, bg });
      }
      for (const c of Array.from(el.children)) visit(c);
    };
    visit(rootEl);
    return out;
  });
}

test.describe('Δ244a console fixes', () => {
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

  for (const theme of ['dark', 'light'] as const) {
    test(`item 2 (${theme}): every text in the search panel has contrast >= 4.5:1; item 1: n of m`, async ({ page, request }) => {
      const F = `hc-244a-${uniq()}.sel`;
      const lines = Array.from({ length: 2000 }, (_, i) => (i % 500 === 99 ? '@call "Login"' : `click id@field${i + 1}`));
      await upload(request, F, lines.join('\n') + '\n');
      await open(page, F, theme);
      await page.locator('.cm-content').click();
      await page.keyboard.press('ControlOrMeta+f');
      const field = page.locator('.cm-panels-top .cm-search input[name=search]');
      await expect(field).toBeFocused();
      // item 2 first (it is the base's failure in both themes): the panel with a query typed in
      await page.keyboard.type('login');
      const all = await contrasts(page, '.cm-panel.cm-search');
      const names = all.map((c) => c.text);
      for (const want of ['next', 'previous', 'all', 'match case', 'regexp', 'by word', 'replace', 'replace all', 'login']) {
        expect(names, `"${want}" is checked`).toContain(want);
      }
      for (const c of all) expect(c.ratio, `"${c.text}" ${c.fg} on rgb(${c.bg.slice(0, 3).join(',')})`).toBeGreaterThanOrEqual(4.5);
      await page.keyboard.press('ControlOrMeta+a');
      await page.keyboard.press('Backspace');
      const count = page.getByTestId('search-count');
      await expect(count).toHaveText('0 of 0');
      // 0 of 0 is in the error colour
      expect(await count.evaluate((e) => getComputedStyle(e).color)).toBe(
        await page.evaluate(() => { const d = document.createElement('span'); d.style.color = 'var(--red)'; document.querySelector('.scm')!.appendChild(d); const c = getComputedStyle(d).color; d.remove(); return c; }),
      );
      await page.keyboard.type('login');
      await expect(count).toHaveText('1 of 4'); // over the whole file, not the rendered part
      await page.keyboard.press('Enter');
      await page.keyboard.press('Enter');
      await expect(count).toHaveText('2 of 4');
      await page.getByRole('checkbox', { name: 'match case' }).check();
      await expect(count).toHaveText('0 of 0');
      await page.getByRole('checkbox', { name: 'match case' }).uncheck();
      await expect(count).toHaveText(/^\d of 4$/);
    });
  }

  test('items 3, 5: one set of report links; a failure shows its lines, not the whole script; then success shows none', async ({ page, request }) => {
    const F = `hc-244a-${uniq()}.sel`;
    await upload(request, F, SCRIPT);
    await fakeRun(page, { ...LINKS, error: ['two', 20, F, 'empty String'], errorType: 'NumberFormatException' }, reportsFor(F, false));
    await open(page, F);
    await page.locator('.tf-content-head').getByRole('button', { name: /▶ Run/ }).click();
    const overlay = page.getByTestId('run-report');
    await expect(overlay).toBeVisible();
    await expect(page.getByText('Open in new tab ↗')).toHaveCount(1);
    await expect(page.getByText('Open Reports →')).toHaveCount(1);
    await expect(overlay.getByText('Open in new tab ↗')).toHaveCount(0);
    await expect(overlay.getByRole('button', { name: 'Hide the report' })).toBeVisible();
    // B2: the summary line
    await expect(page.getByTestId('run-summary-status')).toHaveText('FAILED');
    await expect(page.getByTestId('run-summary-counts')).toContainText('1 passed');
    await expect(page.getByTestId('run-summary-counts')).toContainText('1 failed');
    await expect(page.getByTestId('run-summary-counts')).toContainText('1 skipped');
    await expect(page.getByTestId('run-summary-counts')).toContainText('7.5s');
    await expect(page.getByTestId('run-summary-fail')).toContainText(F + ':20');
    await expect(page.getByTestId('run-summary-fail')).toContainText('NumberFormatException: empty String');
    // B3: 7 lines around line 20, and not the whole script
    const ex = page.getByTestId('run-excerpt');
    await expect(ex.locator('.run-excerpt-line')).toHaveCount(7);
    await expect(ex.locator('.run-excerpt-line.fail')).toContainText('click id@fails-here-244');
    await expect(overlay.getByText('Selenium test')).toBeVisible();
    await expect(overlay).not.toContainText('WHOLE-SCRIPT-244');
    await expect(overlay).not.toContainText('id@step5'); // line 5: outside the 7 lines
    // D2 on the failure row
    await expect(page.getByTestId('run-fail-row')).toContainText('NumberFormatException: empty String');

    // a passed run: no script at all
    await page.unrouteAll({ behavior: 'ignoreErrors' });
    await fakeRun(page, LINKS, reportsFor(F, true));
    await page.getByRole('button', { name: 'Close', exact: true }).click();
    await page.locator('.tf-content-head').getByRole('button', { name: /▶ Run/ }).click();
    await expect(page.getByTestId('run-summary-status')).toHaveText('PASSED');
    await expect(page.getByTestId('run-report').getByText('Selenium test')).toBeVisible();
    await expect(page.getByTestId('run-excerpt')).toHaveCount(0);
    await expect(page.getByTestId('run-report')).not.toContainText('WHOLE-SCRIPT-244');
    await expect(page.getByText('Open in new tab ↗')).toHaveCount(1);
  });

  test('item 5: the Reports tab keeps the full script, collapsed behind "Show script"', async ({ page, request }) => {
    const F = `hc-244a-${uniq()}.sel`;
    await upload(request, F, SCRIPT);
    await fakeRun(page, LINKS, reportsFor(F, true));
    await page.setViewportSize({ width: 1400, height: 900 });
    await page.goto('/app/?report=' + encodeURIComponent('/reports/run244/main.data.json'));
    const show = page.getByText('Show script', { exact: true });
    await expect(show).toBeVisible();
    const pre = page.getByLabel('Script ' + F);
    await expect(pre).toBeHidden();
    await show.click();
    await expect(pre).toBeVisible();
    await expect(pre).toContainText('WHOLE-SCRIPT-244');
  });

  test('item 6: hover does not widen the file list; the toolbar toggle does, and is remembered', async ({ page, request }) => {
    const F = `ui244/b6-a-very-long-file-name-that-will-not-fit-${Math.floor(Math.random() * 1e4)}.sel`;
    await upload(request, F, 'open chrome\n');
    await open(page, F);
    const list = page.getByTestId('tf-list');
    const row = page.locator('.tf-node.tf-file', { hasText: 'b6-a-very-long-file-name' });
    await expect(row).toBeVisible();
    const before = (await list.boundingBox())!;
    const content = (await page.locator('.tf-content').boundingBox())!;
    // hover: nothing moves, and the cut name has its full path as a tooltip
    await row.hover();
    await page.waitForTimeout(600);
    await expect(list).not.toHaveClass(/\bwide\b/);
    expect((await list.boundingBox())!.width).toBeCloseTo(before.width, 0);
    await expect(row).toHaveAttribute('title', F);
    expect(await row.locator('.tf-item-name').evaluate((e) => e.scrollWidth > e.clientWidth)).toBe(true);
    // the toggle, next to « ⊞ ⊟
    const toggle = page.getByTestId('tf-list-wide');
    await expect(page.locator('.tf-list-head').getByTestId('tf-list-wide')).toBeVisible();
    await toggle.click();
    await expect(list).toHaveClass(/\bwide\b/);
    await expect.poll(async () => row.locator('.tf-item-name').evaluate((e) => e.scrollWidth - e.clientWidth)).toBeLessThanOrEqual(1);
    expect((await list.boundingBox())!.width).toBeGreaterThan(before.width);
    const c2 = (await page.locator('.tf-content').boundingBox())!;
    expect(c2.x).toBeCloseTo(content.x, 0); // over the editor: the editor doesn't move
    expect(c2.width).toBeCloseTo(content.width, 0);
    await page.mouse.move(content.x + content.width / 2, content.y + content.height / 2);
    await expect(list).toHaveClass(/\bwide\b/); // leaving doesn't narrow it
    await page.reload();
    await expect(page.getByTestId('tf-list')).toHaveClass(/\bwide\b/); // remembered
    await page.getByTestId('tf-list-wide').click();
    await expect(page.getByTestId('tf-list')).not.toHaveClass(/\bwide\b/);
  });

  test('item 7: the failure row opens the failing line, lit; an import opens; "Report" opens the overlay', async ({ page, request }) => {
    const F = `hc-244a-${uniq()}.sel`;
    const LIB = `hc-244a-lib-${uniq()}.sel`;
    const long = Array.from({ length: 300 }, (_, i) => (i === 249 ? 'click id@the-failing-line-244' : `click id@s${i + 1}`)).join('\n') + '\n';
    await upload(request, F, long);
    await upload(request, LIB, 'goto http://x\ntype "u" id@user\nclick id@lib-fails-244\n');
    await fakeRun(page, { ...LINKS, error: ['x', 250, F.replace(/\//g, '\\'), 'boom'] }, reportsFor(F, false));
    await open(page, F);
    const run = () => page.locator('.tf-content-head').getByRole('button', { name: /▶ Run/ }).click();
    await run();
    const row = page.getByTestId('run-fail-row');
    await expect(row).toBeVisible();
    // the row and its Report link pass axe (verifier round: a button inside a role=button row was nested-interactive)
    const ax = await new AxeBuilder({ page }).include('.dbg .tf-problems').include('.run-report').withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
    expect(ax.violations.filter((v) => v.impact === 'serious' || v.impact === 'critical').map((v) => v.id + ' ' + v.nodes.map((n) => n.target.join(' ')).join(', '))).toEqual([]);
    // "Report" on the row brings the overlay back without leaving the runner
    await page.getByRole('button', { name: 'Hide the report' }).click();
    await expect(page.getByTestId('run-report')).toHaveCount(0);
    await row.getByRole('button', { name: 'Report' }).click();
    await expect(page.getByTestId('run-report')).toBeVisible();
    // the row (keyboard: its line button): the editor, at line 250, scrolled to it and lit; the light fades within 2 s
    await row.getByRole('button', { name: /^L250 / }).focus();
    await page.keyboard.press('Enter');
    const lit = page.locator('.cm-flash-line');
    await expect(lit).toHaveText('click id@the-failing-line-244');
    await expect(lit).toBeInViewport();
    await expect(page.locator('.cm-lineNumbers .cm-activeLineGutter')).toHaveText('250');
    await expect(lit).toHaveCount(0, { timeout: 3500 });
    // a failure inside an imported file opens that file at its line
    await page.unrouteAll({ behavior: 'ignoreErrors' });
    await fakeRun(page, { ...LINKS, error: ['x', 3, LIB, 'boom'] }, reportsFor(F, false));
    await run();
    await page.getByTestId('run-fail-row').click();
    await expect(page.locator('.tf-tab.on .tf-tab-name')).toHaveText(LIB);
    await expect(page.locator('.cm-flash-line')).toHaveText('click id@lib-fails-244');
  });
});
