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
// Δ189 corpus: page objects and fixtures imported from other files (not resolvable from this file alone).
import { expect } from '@playwright/test';
import { test } from './fixtures';
import { InventoryPage } from './pages/inventory';

test.beforeAll(async () => {
  console.log('suite start');
});

test('restock', async ({ page, adminSession }) => {
  const inv = new InventoryPage(page);
  await inv.open();
  await inv.restock('SKU-1', 5);
  await page.locator('text=Saved').waitFor();
  await page.getByRole('row', { name: 'SKU-1' }).getByRole('cell').first().click();
  await expect(page.locator('div:has-text("Restocked")')).toBeVisible();
  await page.waitForLoadState('networkidle');
  await page.setViewportSize({ width: 800, height: 600 });
});

test.afterAll(async ({ request }) => {
  await request.post('https://admin.example.test/api/reset');
});
