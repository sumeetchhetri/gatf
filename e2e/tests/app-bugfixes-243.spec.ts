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
import { clearFixtures } from './helpers';

// Δ243b: the console editor bugs testers hit on 2026-12-04, in a real browser (layout and keyboard can't be checked in
// jsdom). No Selenium browser is needed: the files are written with the raw upload (no parse), and nothing runs.
//  1. a .props (any non-.sel) file showed blank: its textarea was pushed below the gutter, out of the clipped box
//  2. Ctrl/Cmd-F found only the visible part of a long .sel (CodeMirror renders the viewport only)
//  7. a CRLF file opened "unsaved" (Save on, Run off) with no edits; a save must keep CRLF
// The unit side of every item is frontend/src/bugfixes243b.test.tsx.

const uniq = () => `${Date.now()}-${Math.floor(Math.random() * 1e6)}`;

async function upload(request: APIRequestContext, path: string, body: string) {
  const r = await request.post(`/testcasefiles?testcaseFileName=${encodeURIComponent(path)}&upload=true&overwrite=true`, {
    headers: { 'Content-Type': 'application/octet-stream' },
    data: Buffer.from(body, 'utf8'),
  });
  expect(r.ok(), await r.text()).toBe(true);
}
const readBack = async (request: APIRequestContext, path: string) =>
  (await request.get('/testcases?testcaseFileName=' + encodeURIComponent(path))).text();

async function open(page: Page, path: string) {
  await page.setViewportSize({ width: 1280, height: 860 });
  await page.goto('/app/#/testfiles?path=' + encodeURIComponent(path));
  await expect(page.locator('.tf-tab.on .tf-tab-name', { hasText: path.split('/').pop()! })).toBeVisible();
}

test.describe('Δ243b editor fixes', () => {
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

  test('item 1 + 7: a CRLF .props shows its text, opens clean, and a save keeps CRLF', async ({ page, request }) => {
    const F = `hc-243b-${uniq()}.props`;
    await upload(request, F, 'first.key=hello243\r\nsecond.key=2\r\n');
    await open(page, F);
    const ta = page.locator('textarea.ce-ta');
    await expect(ta).toBeVisible();
    await expect(ta).toHaveValue(/^first\.key=hello243\nsecond\.key=2\n?$/);
    const box = (await ta.boundingBox())!;
    const ce = (await page.locator('.tf-edit-main > .ce').boundingBox())!;
    expect(box.width).toBeGreaterThanOrEqual(200);
    expect(box.height).toBeGreaterThanOrEqual(100);
    expect(box.y).toBeLessThan(ce.y + 30); // beside the gutter, not below it
    expect(box.y + box.height).toBeLessThanOrEqual(ce.y + ce.height + 1);
    // the first line is really on screen: the textarea is the top element where it is drawn
    expect(await page.evaluate(([x, y]) => (document.elementFromPoint(x, y) as HTMLElement | null)?.className ?? '', [box.x + 30, box.y + 14]))
      .toContain('ce-ta');
    await expect(page.locator('.tf-tab-dot')).toHaveCount(0); // not "unsaved" (item 7)
    const save = page.locator('.tf-content-head').getByRole('button', { name: 'Save', exact: true });
    await expect(save).toBeDisabled();
    await ta.click();
    await page.keyboard.press('ControlOrMeta+End');
    await page.keyboard.type('third.key=3');
    await expect(page.locator('.tf-tab-dot')).toHaveCount(1);
    await expect(save).toBeEnabled();
    const saved = page.waitForResponse((r) => r.url().includes('/testcases?') && r.request().method() === 'POST');
    await save.click();
    expect((await saved).ok()).toBe(true);
    await expect(page.locator('.tf-tab-dot')).toHaveCount(0);
    const disk = await readBack(request, F);
    expect(disk).toBe('first.key=hello243\r\nsecond.key=2\r\nthird.key=3');
  });

  test('item 7: a CRLF .sel opens clean with Run enabled', async ({ page, request }) => {
    const F = `hc-243b-${uniq()}.sel`;
    await upload(request, F, 'open chrome\r\ngoto http://127.0.0.1:1/\r\nclick id@go\r\n');
    await open(page, F);
    await expect(page.locator('.cm-content')).toContainText('click id@go');
    await expect(page.locator('.tf-tab-dot')).toHaveCount(0);
    await expect(page.locator('.tf-content-head').getByRole('button', { name: /▶ Run/ })).toBeEnabled();
    await expect(page.locator('.tf-content-head').getByRole('button', { name: 'Save', exact: true })).toBeDisabled();
  });

  test('item 2: Ctrl/Cmd-F finds a word on line 1,900 of a 2,000-line script', async ({ page, request }) => {
    const F = `hc-243b-${uniq()}.sel`;
    const lines = Array.from({ length: 2000 }, (_, i) => (i === 1899 ? 'click id@needle243' : `click id@field${i + 1}`));
    await upload(request, F, lines.join('\n') + '\n');
    await open(page, F);
    await expect(page.locator('.cm-content')).toContainText('click id@field1');
    const target = page.locator('.cm-line', { hasText: 'click id@needle243' });
    await expect(target).toHaveCount(0); // not rendered: outside the viewport, so the browser's find can't see it
    await page.locator('.cm-content').click();
    await page.keyboard.press('ControlOrMeta+f');
    const field = page.locator('.cm-panels-top .cm-search input[name=search]');
    await expect(field).toBeVisible();
    await expect(field).toBeFocused();
    await page.keyboard.type('needle243'); // typed (CodeMirror commits the query on keyup/change, not on fill's input)
    await page.keyboard.press('Enter');
    await expect(target).toBeInViewport();
    await expect(page.locator('.cm-searchMatch-selected')).toHaveText('needle243');
    // the selection is the match on line 1,900 (the active line's gutter number)
    await expect(page.locator('.cm-lineNumbers .cm-activeLineGutter')).toHaveText('1900');
    // the editor's search, not the textarea's: no change to the file
    await expect(page.locator('.tf-tab-dot')).toHaveCount(0);
  });
});
