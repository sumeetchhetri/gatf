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
// playwright.config.mjs -- Δ239: headless Chrome, one worker, no retries, no trace/video/screenshots (GATF's side
// runs with trace off too). BENCH_CHROME picks the browser binary for both tools; unset, Playwright uses the
// installed Google Chrome (channel "chrome"), the browser Selenium Manager picks for GATF.
import { defineConfig } from '@playwright/test';

const bin = process.env.BENCH_CHROME;
export default defineConfig({
  testDir: '.',
  testMatch: 'ui.spec.mjs',
  workers: 1,
  retries: 0,
  fullyParallel: false,
  reporter: [['json', { outputFile: process.env.BENCH_PW_JSON || 'pw-results.json' }]],
  use: {
    headless: true,
    trace: 'off', video: 'off', screenshot: 'off',
    ...(bin ? { launchOptions: { executablePath: bin, args: ['--no-sandbox'] } } : { channel: 'chrome' }),
  },
});
