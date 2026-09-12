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

// The config edit -> save round-trip in a real browser. Config save runs a full context init
// server-side (proven headless by the server ITs) and persists — so this is the safe "edit + save".
test('edits and saves the executor config', async ({ page }) => {
  await page.goto('/app/');
  await page.getByRole('button', { name: 'Config' }).click();

  const firstField = page.locator('.sf').getByRole('textbox').first();
  await expect(firstField).toBeVisible();
  await firstField.fill('https://e2e.example/' + Date.now());   // Δ163p: a new value each run, or a re-run on a reused server is not dirty

  const save = page.getByRole('button', { name: 'Save', exact: true });
  await expect(save).toBeEnabled(); // becomes enabled once the form is dirty
  await save.click();
  await expect(page.getByText('saved ✓')).toBeVisible();
});
