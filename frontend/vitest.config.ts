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
      // T0-5 ratchet. Δ186 measured the base (53.13% lines/stmts, 62.29% funcs, 79.73% branches); Δ202 lifted lines/stmts
      // to the F1 target (measured 78.1% lines/stmts, 88.6% funcs, 84.9% branches on 2026-11-16). Merged floors = the
      // higher of the two per metric. Raise them as tests land; never lower them.
      // Δ210: vitest 2 -> 5. Vitest 4+ always remaps v8 coverage AST-aware, which counts many more branches: the same
      // 490 tests measured 85.42% branches (3852/4509) on vitest 2.1.9 and 69.38% (3989/5749) on vitest 5.1.1, so the
      // branch floor is re-based on the new measure (79 -> 69), not lowered. Lines/statements/functions also read lower
      // on the new measure (lines 80.74 -> 76.53, functions 87.67 -> 71.01) but stay above 60/60/62. Ratchet from here.
      thresholds: { lines: 60, statements: 60, functions: 62, branches: 69 },
    },
  },
});
