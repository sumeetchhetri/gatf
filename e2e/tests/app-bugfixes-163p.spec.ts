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

// Δ163p: one spec per editor bug Sumeet reported on 2026-11-02, on the real server + SPA. Each fails on the 5.0.1 build
// (GATF_E2E_JAR=<5.0.1 jar>, see DELTA-163p.md for the base-vs-fixed runs). Bug 8 (trace contrast) is a vitest.

async function putFile(request: APIRequestContext, path: string, body: string) {
  await request.post('/testcasefiles?testcaseFileName=' + path);
  await request.post('/testcases?testcaseFileName=' + path, { headers: { 'Content-Type': 'text/plain' }, data: body });
}
const LONG = 'open chrome\ngoto about:blank\n' + Array.from({ length: 220 }, (_, i) => `// line ${i + 3}`).join('\n') + '\n';

async function openPath(page: Page, path: string) {
  await page.goto('/app/#/testfiles?path=' + path);
  await expect(page.locator('.tf-tab.on')).toContainText(path.split('/').pop()!);
  await expect(page.locator('.cm-content')).toBeVisible();
}
const box = async (page: Page, sel: string) => (await page.locator(sel).first().boundingBox())!;
const dirRow = (page: Page, path: string) => page.locator(`.tf-node.tf-dir[title="${path}"]`);

test.describe('Δ163p reported bugs', () => {
  test.beforeAll(async ({ playwright, baseURL }, testInfo) => {
    testInfo.setTimeout(180_000);
    const rq = await playwright.request.newContext({ baseURL });
    await clearFixtures(rq);
    // create only (the server seeds "open chrome"): no parse/compile per file, so a loaded machine stays well in time
    for (let i = 0; i < 60; i++) await rq.post(`/testcasefiles?testcaseFileName=bulk/b1-f${String(i).padStart(2, '0')}.sel`);
    await putFile(rq, 'ui/b1-long.sel', LONG);
    await rq.dispose();
  });
  test.afterAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    await clearFixtures(rq);
    await rq.dispose();
  });

  test('bug 1: the list and the editor scroll independently; the page does not scroll', async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 800 });
    await openPath(page, 'ui/b1-long.sel');
    await page.getByTitle('Expand all folders').click();
    await expect(page.locator('.tf-node.tf-file', { hasText: 'b1-f59.sel' })).toBeAttached();
    // nothing outside the two panes scrolls
    const pageScroll = await page.evaluate(() => {
      const v = document.querySelector('.view') as HTMLElement;
      return { doc: document.scrollingElement!.scrollHeight - window.innerHeight, view: v.scrollHeight - v.clientHeight };
    });
    expect(pageScroll.doc).toBeLessThanOrEqual(1);
    expect(pageScroll.view).toBeLessThanOrEqual(1);
    // the list is its own scroll area
    const list = page.locator('.tf-list');
    expect(await list.evaluate((e) => e.scrollHeight - e.clientHeight)).toBeGreaterThan(100);
    const navBefore = await box(page, '.nav');
    const edBefore = await box(page, '.cm-editor');
    expect(edBefore.y + edBefore.height).toBeLessThanOrEqual(800);
    expect(800 - (edBefore.y + edBefore.height)).toBeLessThan(80); // the editor takes the remaining height
    await page.mouse.move((await box(page, '.tf-list')).x + 40, 400);
    await page.mouse.wheel(0, 3000);
    await expect.poll(() => list.evaluate((e) => e.scrollTop)).toBeGreaterThan(100);
    const edAfter = await box(page, '.cm-editor');
    expect(edAfter.y).toBeCloseTo(edBefore.y, 0);
    expect((await box(page, '.nav')).y).toBeCloseTo(navBefore.y, 0);
    await expect(page.locator('.tf-content-head')).toBeInViewport();
    // the editor scrolls itself, the list stays put
    const listTop = await list.evaluate((e) => e.scrollTop);
    await page.mouse.move(edBefore.x + 200, edBefore.y + 200);
    await page.mouse.wheel(0, 2000);
    await expect.poll(() => page.locator('.cm-scroller').evaluate((e) => e.scrollTop)).toBeGreaterThan(100);
    expect(await list.evaluate((e) => e.scrollTop)).toBe(listTop);
    expect((await box(page, '.cm-editor')).y).toBeCloseTo(edBefore.y, 0);
  });

  test('bug 2: one toolbar row (Heal and Pick folded in), the editor right below it', async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 800 });
    await openPath(page, 'ui/b1-long.sel');
    const head = page.locator('.tf-content-head');
    const names = ['Save', '▶ Run', '🐞 Debug', '👁 Watch', '🩹 Heal', '⌖ Pick', 'Rename'];
    const ys: number[] = [];
    const hs: number[] = [];
    for (const n of names) {
      const b = head.getByRole('button', { name: n, exact: false }).first();
      await expect(b, n).toBeVisible();
      const bb = (await b.boundingBox())!;
      ys.push(bb.y + bb.height / 2);
      hs.push(bb.height);
    }
    // one row: same vertical centre and the same height, whatever font renders the emoji (macOS's is taller)
    expect(Math.max(...ys) - Math.min(...ys)).toBeLessThanOrEqual(1);
    expect(Math.max(...hs) - Math.min(...hs)).toBeLessThanOrEqual(1);
    await expect(page.locator('.heal-bar')).toHaveCount(0); // no extra rows while there is nothing to show
    await expect(page.locator('.pick-bar')).toHaveCount(0);
    const hb = await box(page, '.tf-content-head');
    const ed = await box(page, '.cm-editor');
    expect(ed.y - (hb.y + hb.height)).toBeLessThan(16);
  });

  test('bug 2 with a long path, 1280 to 800 px: no button is clipped; what does not fit is in the ⋯ menu', async ({ page, request }) => {
    const deep = 'deep/folder/with-a-rather-long-name/another-level/b2-my-checkout-flow-regression.sel';
    await putFile(request, deep, 'open chrome\n');
    const names = ['Save', '▶ Run', 'Reset', '🐞 Debug', '👁 Watch', '🩹 Heal', '⌖ Pick', 'Rename'];
    for (const w of [1280, 1100, 1000, 900, 800]) {
      await page.setViewportSize({ width: w, height: 800 });
      await openPath(page, deep);
      const head = page.locator('.tf-content-head');
      // the buttons mount after the editor (Heal/Pick fill their slots later) and the toolbar re-measures when they do:
      // wait for that layout to settle instead of reading the first frame (the read raced it: 3 in 10 on macOS)
      const overflow = async () => {
        const h = (await head.boundingBox())!;
        const rs = await head.locator('button:visible').evaluateAll((bs) => bs.map((b) => b.getBoundingClientRect().right));
        return Math.max(0, ...rs.map((r) => r - (h.x + h.width + 1)));
      };
      await expect.poll(overflow, { message: `${w}px: a toolbar button stays past the edge`, timeout: 3000 }).toBe(0);
      const hb = (await head.boundingBox())!;
      const vis = await head.locator('button:visible').evaluateAll((bs) => bs.map((b) => { const r = b.getBoundingClientRect(); return [b.textContent!.trim(), r.left, r.right]; }));
      for (const [n, l, r] of vis as [string, number, number][]) {
        expect(l, `${w}px ${n}`).toBeGreaterThanOrEqual(hb.x - 1);
        expect(r, `${w}px ${n}`).toBeLessThanOrEqual(hb.x + hb.width + 1);
      }
      expect(await page.locator('.tf-content').evaluate((e) => e.scrollLeft), `${w}px`).toBe(0);
      const shown = (vis as [string][]).map((v) => v[0]);
      const missing = names.filter((n) => !shown.some((s) => s.startsWith(n)));
      if (missing.length) {
        await head.getByRole('button', { name: 'More actions' }).click();
        for (const n of missing) await expect(head.getByRole('button', { name: n }), `${w}px ⋯ ${n}`).toBeVisible();
        await page.keyboard.press('Escape');
      }
      await expect(page.locator('.cm-line').first()).toHaveText('open chrome'); // the editor is not shifted sideways
    }
  });

  test('bugs 1-2 at phone width: no page scroll, one toolbar row, secondary actions in the ⋯ menu', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 800 });
    await openPath(page, 'ui/b1-long.sel');
    const m = await page.evaluate(() => {
      const v = document.querySelector('.view') as HTMLElement;
      return { w: document.documentElement.scrollWidth - window.innerWidth, h: document.scrollingElement!.scrollHeight - window.innerHeight,
        vh: v.scrollHeight - v.clientHeight, vw: v.scrollWidth - v.clientWidth };
    });
    expect(m).toEqual({ w: 0, h: 0, vh: 0, vw: 0 });
    const head = page.locator('.tf-content-head');
    const more = head.getByRole('button', { name: 'More actions' });
    await expect(more).toBeVisible();
    const vis = head.locator('button:visible');
    const ys = await vis.evaluateAll((bs) => bs.map((b) => Math.round(b.getBoundingClientRect().y)));
    expect(Math.max(...ys) - Math.min(...ys)).toBeLessThanOrEqual(2);
    await more.click();
    await expect(head.getByRole('button', { name: '🩹 Heal' })).toBeVisible();
    await expect(head.getByRole('button', { name: '⌖ Pick' })).toBeVisible();
    await expect(head.getByRole('button', { name: '🐞 Debug' })).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(head.getByRole('button', { name: '🩹 Heal' })).toBeHidden();
    const ed = await box(page, '.cm-editor');
    expect(ed.height).toBeGreaterThan(250);
    expect(ed.y + ed.height).toBeLessThanOrEqual(800);
  });

  test('bug 3: folders start collapsed; only the path to the active file opens; opened folders are remembered', async ({ page }) => {
    await page.goto('/app/');
    await page.getByRole('button', { name: 'Test Files' }).click();
    await expect(dirRow(page, 'ui')).toBeVisible();
    await expect(page.locator('.tf-node.tf-dir .tf-caret', { hasText: '▾' })).toHaveCount(0);
    await expect(page.locator('.tf-node.tf-dir')).toHaveCount(await page.locator('.tf-tree > div > .tf-node.tf-dir').count()); // only top level
    await page.goto('/app/#/testfiles?path=ui/lib/auth.sel');
    await expect(page.locator('.tf-node.tf-file.sel')).toContainText('auth.sel');
    await expect(dirRow(page, 'ui').locator('.tf-caret')).toHaveText('▾');
    await expect(dirRow(page, 'ui/lib').locator('.tf-caret')).toHaveText('▾');
    await expect(dirRow(page, 'api').locator('.tf-caret')).toHaveText('▸');
    await dirRow(page, 'api').click();
    await expect(dirRow(page, 'api').locator('.tf-caret')).toHaveText('▾');
    await page.goto('/app/#/testfiles');
    await page.reload();
    await expect(dirRow(page, 'api').locator('.tf-caret')).toHaveText('▾'); // remembered
    await expect(dirRow(page, 'bulk').locator('.tf-caret')).toHaveText('▸');
  });

  test('bug 4: the full relative path is the tooltip of the row, the name and the tab', async ({ page }) => {
    await openPath(page, 'ui/lib/auth.sel');
    const row = page.locator('.tf-node.tf-file.sel');
    await expect(row).toHaveAttribute('title', 'ui/lib/auth.sel');
    await expect(row.locator('.tf-item-name')).toHaveAttribute('title', 'ui/lib/auth.sel');
    await expect(dirRow(page, 'ui/lib')).toHaveAttribute('title', 'ui/lib');
    await expect(dirRow(page, 'ui/lib').locator('.tf-dir-name')).toHaveAttribute('title', 'ui/lib');
    await expect(page.locator('.tf-tab.on')).toHaveAttribute('title', 'ui/lib/auth.sel');
    await expect(page.locator('.tf-tab.on .tf-tab-name')).toHaveAttribute('title', 'ui/lib/auth.sel');
  });

  test('bug 5: the chevron is a 28x28 button with a 16px glyph, aria-expanded, arrow keys open and close', async ({ page }) => {
    await page.goto('/app/');
    await page.getByRole('button', { name: 'Test Files' }).click();
    const btn = dirRow(page, 'api').locator('button.tf-caret-btn');
    await expect(btn).toBeVisible();
    const b = (await btn.boundingBox())!;
    expect(b.width).toBeGreaterThanOrEqual(28);
    expect(b.height).toBeGreaterThanOrEqual(28);
    await expect(btn.locator('.tf-caret')).toHaveCSS('font-size', '16px');
    await expect(btn).toHaveAttribute('aria-expanded', 'false');
    await btn.focus();
    await page.keyboard.press('ArrowRight');
    await expect(btn).toHaveAttribute('aria-expanded', 'true');
    await expect(page.locator('.tf-node.tf-file[title^="api/"]').first()).toBeVisible();
    await page.keyboard.press('ArrowRight'); // already open: stays open
    await expect(btn).toHaveAttribute('aria-expanded', 'true');
    await page.keyboard.press('ArrowLeft');
    await expect(btn).toHaveAttribute('aria-expanded', 'false');
    await expect(page.locator('.tf-node.tf-file[title^="api/"]')).toHaveCount(0);
    await page.keyboard.press('Enter'); // a real button: Enter toggles
    await expect(btn).toHaveAttribute('aria-expanded', 'true');
  });

  test('bug 6: an unclosed quote is ONE seleasy error with its column; a javac error reads as seleasy, details hold javac', async ({ page, request }) => {
    const cases: [string, string, RegExp, RegExp | null][] = [
      ['ui/b6-quote.sel', 'open chrome\ngoto about:blank\n?? id@passwordId type "secret\nclick id@login\n', /L3:23.*Unclosed quote; started at column 23/, null],
      ['ui/b6-types.sel', 'open chrome\ngoto about:blank\nexec int x = "a";\n', /L3.*Type mismatch: String cannot be used as int/, /incompatible types/],
    ];
    for (const [path, body, row, details] of cases) {
      await putFile(request, path, body);
      await openPath(page, path);
      await page.locator('.cm-content').click();
      await page.keyboard.press('ControlOrMeta+End');
      await page.keyboard.type(' ');
      await page.getByRole('button', { name: 'Save', exact: true }).click();
      const problems = page.locator('.tf-problem');
      await expect(problems.first(), path).toBeVisible({ timeout: 60_000 });
      await expect(problems).toHaveCount(1); // base: 5 javac errors for the quote, one per javac message
      await expect(problems.first()).toContainText(row);
      // the visible message is seleasy: no javac wording outside the details toggle
      const visible = await problems.first().evaluate((e) => (e as HTMLElement).innerText);
      expect(visible).not.toMatch(/generated line|Java compile error|unclosed string literal/);
      await expect(page.locator('.cm-gutter-lint .cm-lint-marker-error')).toHaveCount(1);
      if (details) {
        await problems.first().getByText('details').click();
        await expect(problems.first().locator('.tf-problem-details pre')).toContainText(details);
      } else {
        await expect(problems.first().locator('.tf-problem-details')).toHaveCount(0);
      }
    }
  });

  test('bug 7: after a save with errors, fixing the text back is saveable; errors go stale on edit', async ({ page, request }) => {
    const good = 'open chrome\ngoto about:blank\n?? id@passwordId type "secret"\n';
    await putFile(request, 'ui/b7-save.sel', good);
    await openPath(page, 'ui/b7-save.sel');
    await page.locator('.cm-content').click();
    await page.keyboard.press('ControlOrMeta+End');
    await page.keyboard.press('ArrowUp');
    await page.keyboard.press('End');
    await page.keyboard.press('Backspace'); // drop the closing quote
    await page.getByRole('button', { name: 'Save', exact: true }).click();
    await expect(page.locator('.tf-problem').first()).toBeVisible({ timeout: 60_000 }); // (how many is bug 6)
    expect(await (await request.get('/testcases?testcaseFileName=ui/b7-save.sel')).text()).toContain('type "secret\n'); // written
    await page.locator('.cm-line').nth(2).click();
    await page.keyboard.press('End');
    await page.keyboard.type('"'); // back to the text that was on disk before
    await expect(page.locator('.cm-line').nth(2)).toHaveText('?? id@passwordId type "secret"');
    const save = page.getByRole('button', { name: 'Save', exact: true });
    await expect(save).toBeEnabled(); // base: disabled (draft == the old baseline), broken text stays on disk
    await expect(page.locator('.tf-problems.stale')).toBeVisible(); // stale once the draft changes
    await expect(page.locator('.cm-gutter-lint .cm-lint-marker-error')).toHaveCount(0);
    await save.click();
    await expect(page.locator('.cfg-ok')).toContainText('saved', { timeout: 60_000 });
    await expect(page.locator('.tf-problem')).toHaveCount(0);
    expect(await (await request.get('/testcases?testcaseFileName=ui/b7-save.sel')).text()).toBe(good);
  });
});

// Δ163p (bug 9, reported 2026-11-02 after the first pack): the Selenium run summary showed no TOTAL / SUCCESS / FAILED /
// UNKNOWN counts. A real run with a passing subtest, a `pass "…"` checkpoint, a skipped subtest and a failing one.
test.describe('Δ163p bug 9: run summary counts (needs a browser)', () => {
  test.skip(!HAS_BROWSER, 'set GATF_SELENIUM_GRID or GATF_E2E_CHROMEDRIVER');
  test.afterAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    await clearFixtures(rq);
    await rq.dispose();
  });

  test('subtests, scripts and checks are counted apart; the counts filter the table', async ({ page, request }) => {
    test.setTimeout(300_000);
    const page0 = HEAL_PAGE;
    const F = 'b9-summary.sel';
    await putFile(request, F, ['open chrome', 'goto ' + page0, '@call "ok1"', '@call "chk"', '@call "sk"', '@call "bad1"', '',
      'subtest "ok1"', '{', '    ??3 css@"h1"', '}', 'subtest "chk"', '{', '    ??3 css@"h1"', '    pass "Heading shown"', '}',
      'skip subtest "sk"', '{', '    ??3 css@"h1"', '}', 'subtest "bad1"', '{', '    ??2 css@"#no-such"', '}', ''].join('\n'));
    await openPath(page, F);
    const done = page.waitForResponse((r) => r.url().includes('action=playTest'), { timeout: 180_000 });
    await page.locator('.tf-content-head').getByRole('button', { name: '▶ Run' }).click();
    await done;
    const paths = (await (await request.get('/reports?action=paths&type=sel')).json()) as { paths: Record<string, unknown>[] };
    const run = Object.keys(paths.paths[0])[0];
    const fin = (await (await request.get(`/reports/${run}/selenium-index.data.json`)).json()) as { indexes: { local: Record<string, string> } };
    const idx = `/reports/${run}/` + Object.values(fin.indexes.local)[0].replace(/\.html$/, '.data.json');
    await page.goto('/app/?report=' + encodeURIComponent(idx));

    const sub = page.getByTestId('sel-count-subtests');
    await expect(sub.locator('.rv-stat-num')).toHaveText('4'); // ok1, chk, sk, bad1: the checkpoint is not a 5th
    await expect(sub).toContainText('2 passed');
    await expect(sub).toContainText('1 failed');
    await expect(sub).toContainText('1 not run');
    await expect(page.getByTestId('sel-count-scripts')).toContainText('1 failed');
    await expect(page.getByTestId('sel-count-checks').locator('.rv-stat-num')).toHaveText('1');
    await expect(page.getByTestId('sel-pass-rate')).toContainText('66.7%');
    await expect(page.getByTestId('sel-script-counts')).toContainText('4 subtests: 2 passed · 1 failed · 1 not run · 1 check');
    const rows = page.locator('.rv-block .grid-table tbody tr');
    await expect(rows).toHaveCount(4);
    // 6.0: the checkpoint sits in "Checks and errors" as a tag + message, the subtest name alone in its column
    await expect(rows.filter({ hasText: 'chk (1)' }).locator('.rv-check-tag')).toHaveText('PASS');
    await expect(rows.filter({ hasText: 'chk (1)' }).locator('.rv-check-msg')).toHaveText('Heading shown');
    await expect(rows.filter({ hasText: 'chk (1)' }).locator('.rv-subtest-name')).toHaveText('chk (1)');
    await page.getByRole('button', { name: /^Failed/ }).click();
    await expect(rows).toHaveCount(1);
    await expect(rows.first()).toContainText('bad1 (1)');
    await page.getByRole('button', { name: /^Not run/ }).click();
    await expect(rows).toHaveCount(1);
    await expect(rows.first()).toContainText('sk (1)');
    await expect(rows.first()).toContainText('NOT RUN');
  });

  test('blind verifier round: a failure in the main flow, a top-level pass and a warn are counted for what they are', async ({ page, request }) => {
    test.setTimeout(300_000);
    const page0 = HEAL_PAGE;
    const F = 'b9-mainflow.sel';
    await putFile(request, F, ['open chrome', 'goto ' + page0, '@call "ok1"', '@call "w1"', 'pass "top level ok"', '??2 css@"#no-such"', '',
      'subtest "ok1"', '{', '    ??3 css@"h1"', '}', 'subtest "w1"', '{', '    ??3 css@"h1"', '    warn "soft warning"', '}', ''].join('\n'));
    await openPath(page, F);
    const done = page.waitForResponse((r) => r.url().includes('action=playTest'), { timeout: 180_000 });
    await page.locator('.tf-content-head').getByRole('button', { name: '▶ Run' }).click();
    await done;
    const paths = (await (await request.get('/reports?action=paths&type=sel')).json()) as { paths: Record<string, unknown>[] };
    const run = Object.keys(paths.paths[0])[0];
    const fin = (await (await request.get(`/reports/${run}/selenium-index.data.json`)).json()) as { indexes: { local: Record<string, string> } };
    await page.goto('/app/?report=' + encodeURIComponent(`/reports/${run}/` + Object.values(fin.indexes.local)[0].replace(/\.html$/, '.data.json')));
    const sub = page.getByTestId('sel-count-subtests');
    await expect(sub.locator('.rv-stat-num')).toHaveText('2'); // ok1, w1: neither "null [top level ok]" nor the warn row
    await expect(sub).toContainText('+ 1 script failed outside any subtest');
    // 6.0: w1 passed but fired a warn checkpoint: it is warned (neither passed nor failed)
    await expect(sub).toContainText('1 passed');
    await expect(sub).toContainText('0 failed');
    await expect(sub).toContainText('1 warned');
    await expect(page.locator('.rv-block .grid-table tbody tr', { hasText: 'w1 (1)' })).toContainText('WARNED');
    await expect(page.getByTestId('sel-pass-rate')).not.toContainText('100%'); // the base view said 100% for a failed run
    await expect(page.getByTestId('sel-count-checks')).toContainText('1 passed');
    await expect(page.getByTestId('sel-count-checks')).toContainText('1 warned');
    await expect(page.locator('.rv-script-checks .rv-check-msg')).toHaveText('top level ok');
    await expect(page.getByTestId('sel-script-counts')).toContainText('failed outside any subtest');
    await expect(page.getByRole('button', { name: /^Warned/ })).toContainText('1'); // w1
    await page.getByRole('button', { name: /^Failed/ }).click();
    await expect(page.getByRole('button', { name: /^Failed/ })).toContainText('1'); // the main flow
    await expect(page.locator('.rv-script-error')).toContainText('no-such');
    // the runtime records w1 as WARNED and its checkpoint as WARNING; the warn is not a test of its own
    const rows = Object.values((await (await request.get(`/reports/${run}/` + Object.values(fin.indexes.local)[0].replace(/\.html$/, '.data.json'))).json())
      .testsMap.local[0] as Record<string, Record<string, string[][]>>)[0];
    const statuses = Object.fromEntries(Object.values(rows)[0].map((r) => [r[0], r[2]]));
    expect(statuses['w1 (1)']).toBe('WARNED');
    expect(statuses['w1 (1) [soft warning]']).toBe('WARNING');
    expect(statuses['null [top level ok]']).toBe('PASS');
  });

  test('a subtest @called before its definition and never reached counts as not run', async ({ page, request }) => {
    // base: the generated code registered only calls written after the subtest, so "never" was missing from the run
    test.setTimeout(300_000);
    const page0 = HEAL_PAGE;
    const F = 'b9-unreached.sel';
    await putFile(request, F, ['open chrome', 'goto ' + page0, '@call "bad1"', '@call "never"', '',
      'subtest "bad1"', '{', '    ??2 css@"#no-such"', '}', 'subtest "never"', '{', '    ??3 css@"h1"', '}', ''].join('\n'));
    await openPath(page, F);
    const done = page.waitForResponse((r) => r.url().includes('action=playTest'), { timeout: 180_000 });
    await page.locator('.tf-content-head').getByRole('button', { name: '▶ Run' }).click();
    await done;
    const paths = (await (await request.get('/reports?action=paths&type=sel')).json()) as { paths: Record<string, unknown>[] };
    const run = Object.keys(paths.paths[0])[0];
    const fin = (await (await request.get(`/reports/${run}/selenium-index.data.json`)).json()) as { indexes: { local: Record<string, string> } };
    await page.goto('/app/?report=' + encodeURIComponent(`/reports/${run}/` + Object.values(fin.indexes.local)[0].replace(/\.html$/, '.data.json')));
    const sub = page.getByTestId('sel-count-subtests');
    await expect(sub.locator('.rv-stat-num')).toHaveText('2');
    await expect(sub).toContainText('1 failed');
    await expect(sub).toContainText('1 not run');
    const never = page.locator('.rv-block .grid-table tbody tr').filter({ hasText: 'never' });
    await expect(never).toContainText('NOT RUN');
    await expect(never).toContainText('Not reached');
  });
});


// Δ163p (reported 2026-11-03): the console opened on Reports, and nested folders did not read as nested (a folder's
// files sat left of its subfolders' labels, one 14px step, no guide), so it was unclear what belonged to what.
test.describe('Δ163p landing view and folder hierarchy', () => {
  const T = ['b16t/b16-root.sel', 'b16t/alpha/b16-one.sel', 'b16t/alpha/deep/b16-two.sel', 'b16t/alpha/deep/deeper/b16-three.sel', 'b16t/beta/b16-b.sel'];
  test.beforeAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    for (const f of T) await rq.post('/testcasefiles?testcaseFileName=' + f);
    await rq.dispose();
  });
  test.afterAll(async ({ playwright, baseURL }) => {
    const rq = await playwright.request.newContext({ baseURL });
    await clearFixtures(rq);
    await rq.dispose();
  });

  test('a first visit opens Test Files; #/reports still opens Reports', async ({ page }) => {
    await page.goto('/app/');
    await expect(page.locator('.tf-view')).toBeVisible();
    await expect(page.locator('.tf-node').first()).toBeVisible();
    await page.goto('/app/#/');
    await expect(page.locator('.tf-view')).toBeVisible();
    await page.goto('/app/#/reports');
    await expect(page.locator('.tf-view')).toHaveCount(0);
    await expect(page.getByRole('heading', { name: /Reports/ }).first()).toBeVisible();
  });

  test('nested folders: one step per level, files aligned with sibling folders, a guide line per open folder', async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 900 });
    await page.goto('/app/#/testfiles?path=b16t/alpha/deep/deeper/b16-three.sel');
    await expect(page.locator('.tf-tab.on')).toContainText('b16-three.sel');
    const fileRow = (name: string) => page.locator('.tf-node.tf-file', { hasText: name });
    const left = async (l: import('@playwright/test').Locator) => (await l.boundingBox())!.x;
    // the chevron of a folder and the empty slot of a file at the same level start at the same x
    const lvl = async (p: string) => left(dirRow(page, p).locator('.tf-caret-btn'));
    const top = await lvl('b16t'), alpha = await lvl('b16t/alpha'), deep = await lvl('b16t/alpha/deep'), deeper = await lvl('b16t/alpha/deep/deeper');
    expect(alpha - top).toBe(16);
    expect(deep - alpha).toBe(16);
    expect(deeper - deep).toBe(16);
    expect(await left(fileRow('b16-root.sel').locator('.tf-twist'))).toBe(alpha); // b16t's file = b16t's subfolders
    expect(await left(fileRow('b16-one.sel').locator('.tf-twist'))).toBe(deep); // alpha's file = alpha's subfolder
    expect(await left(fileRow('b16-two.sel').locator('.tf-twist'))).toBe(deeper);
    expect(await left(fileRow('b16-three.sel').locator('.tf-twist'))).toBe(deeper + 16);
    // the file's name starts right of its parent folder's name
    expect(await left(fileRow('b16-one.sel').locator('.tf-item-name'))).toBeGreaterThan(await left(dirRow(page, 'b16t/alpha').locator('.tf-dir-name')));
    // each open folder's contents carry a guide line under its chevron, left of the contents
    const guide = await page.locator('#tf-g-b16t\\/alpha').evaluate((g) => {
      const cs = getComputedStyle(g, '::before');
      return { w: cs.borderLeftWidth, left: g.getBoundingClientRect().x + parseFloat(cs.left) };
    });
    expect(guide.w).toBe('1px');
    expect(guide.left).toBeGreaterThan(alpha);
    expect(guide.left).toBeLessThan(deep);
    // the hierarchy itself: every row of alpha's contents is inside alpha's group
    await expect(page.locator('#tf-g-b16t\\/alpha .tf-node.tf-file')).toHaveCount(3);
    await expect(page.locator('#tf-g-b16t\\/alpha .tf-node.tf-dir')).toHaveCount(2);
  });
});
