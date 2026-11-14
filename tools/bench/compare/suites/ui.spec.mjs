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
// ui.spec.mjs -- Δ239: the Playwright twin of lib.mjs selScript(): the same steps, BENCH_UI_TESTS times.
import { test, expect } from '@playwright/test';

const url = process.env.BENCH_APP_URL;
// the items come from lib.mjs UI_ITEMS (compare.mjs passes them); the default is the same list
const items = JSON.parse(process.env.BENCH_UI_ITEMS || '["alpha","beta","gamma"]');
const n = Number(process.env.BENCH_UI_TESTS || 1);

for (let t = 0; t < n; t++) {
  test(`bench-${t}`, async ({ page }) => {
    await page.goto(url);
    await page.locator('#user').fill('bench');
    await page.locator('#pass').fill('secret');
    await page.locator('#signin').click();
    await expect(page.locator('#welcome')).toHaveText('Welcome bench');
    for (const it of items) {
      await page.locator('#item').fill(it);
      await page.locator('#add').click();
    }
    await expect(page.locator('#count')).toHaveText(String(items.length));
  });
}
