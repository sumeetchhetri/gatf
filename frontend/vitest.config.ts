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
/// <reference types="vitest/config" />
import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

// Test-only config, kept separate from vite.config.ts (the /app production build).
//   npm test       -> vitest run
//   npm run coverage -> vitest run --coverage
export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    globals: false,
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    coverage: {
      provider: 'v8',
      include: ['src/**/*.{ts,tsx}'],
      exclude: ['src/**/*.test.{ts,tsx}', 'src/test/**', 'src/main.tsx'],
      // Δ186: text for the log, json-summary for the CI step summary, html + lcov for the frontend-coverage artifact.
      reporter: ['text', 'json-summary', 'html', 'lcov'],
      // T0-5 ratchet, Δ186 re-measure: floors at the 2026-11-16 baseline rounded down (53.13% lines/stmts, 62.29% funcs,
      // 79.73% branches). Raise them as tests land; never lower them.
      thresholds: { lines: 53, statements: 53, functions: 62, branches: 79 },
    },
  },
});
