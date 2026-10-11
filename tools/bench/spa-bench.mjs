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
// spa-bench.mjs -- Δ204: the SPA side of a large report. Builds an api-report sidecar with N results (the shape
// ReportHandler writes), then times what the console does with it: JSON.parse of the sidecar and the first render of
// ApiReportView (react-dom/server, so no browser is needed). Run after `npm --prefix frontend ci`:
//
//   node tools/bench/spa-bench.mjs [results=10000] [--reps 5] [--json out.json]
import { build } from '../../frontend/node_modules/esbuild/lib/main.js';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const here = dirname(fileURLToPath(import.meta.url));
const front = resolve(here, '../../frontend');
const args = process.argv.slice(2);
let n = 10000, reps = 5, jsonOut = null;
for (let i = 0; i < args.length; i++) {
  if (args[i] === '--reps') reps = Number(args[++i]);
  else if (args[i] === '--json') jsonOut = args[++i];
  else n = Number(args[i]);
}

function sidecar(count) {
  const perFile = 500;
  const testcaseReports = {};
  const testcaseStats = [];
  const groupStats = [];
  for (let f = 0; f * perFile < count; f++) {
    const id = `f${f}.json`;
    const rows = [];
    for (let i = f * perFile; i < Math.min(count, (f + 1) * perFile); i++) {
      const failed = i % 50 === 0;
      rows.push({
        workflowName: null, status: failed ? 'Failed' : 'Success', numberOfRuns: 1, executionTime: i % 97,
        executionTimes: [], requestContent: null, responseHeaders: 'Content-Type: application/json',
        responseContent: `{"id":"${i}","ok":true,"items":[1,2,3]}`, error: failed ? 'expected node missing' : null,
        actualUrl: `http://127.0.0.1/items/${i}`, errorText: null, testIdentifier: `c${i}`, url: `/items/${i}`,
        method: 'GET', responseStatusCode: 200, responseContentType: 'application/json',
      });
      testcaseStats.push({ identifier: id, sourceFileName: id, workflowName: null, testCaseName: `c${i}`,
        status: failed ? 'Failed' : 'Success', executionTime: i % 97 });
    }
    testcaseReports[id] = rows;
    groupStats.push({ sourceFile: id, totalTestCount: rows.length, failedTestCount: Math.ceil(rows.length / 50),
      skippedTestCount: 0, totalRuns: 0, failedRuns: 0, executionTime: 1000 });
  }
  return JSON.stringify({ type: 'api-report', suiteStats: { totalTestCount: count, failedTestCount: Math.ceil(count / 50),
    skippedTestCount: 0, executionTime: 5000, groupStats }, testcaseStats, testcaseReports, compareStats: {} });
}

const work = mkdtempSync(join(tmpdir(), 'gatf-spa-bench-'));
try {
  const entry = join(work, 'entry.tsx');
  writeFileSync(entry, `import { renderToString } from 'react-dom/server';
import { createElement } from 'react';
import ApiReportView from ${JSON.stringify(join(front, 'src/views/ApiReportView'))};
export function render(data) { return renderToString(createElement(ApiReportView, { data })); }
`);
  const out = join(work, 'bundle.cjs');
  await build({ entryPoints: [entry], bundle: true, platform: 'node', format: 'cjs', outfile: out, logLevel: 'error',
    nodePaths: [join(front, 'node_modules')], loader: { '.css': 'empty', '.svg': 'empty', '.png': 'empty' },
    define: { 'process.env.NODE_ENV': '"production"', 'import.meta.env.DEV': 'false' } });
  globalThis.window ??= { location: { search: '', hash: '', origin: 'http://localhost', pathname: '/app/' },
    addEventListener() {}, removeEventListener() {}, localStorage: { getItem: () => null, setItem() {} } };
  const { render } = createRequire(import.meta.url)(out);

  const text = sidecar(n);
  const parseMs = [], renderMs = [];
  let html = '';
  render(JSON.parse(sidecar(200)));   // warm-up
  for (let r = 0; r < reps; r++) {
    let t = performance.now();
    const data = JSON.parse(text);
    parseMs.push(Math.round(performance.now() - t));
    t = performance.now();
    html = render(data);
    renderMs.push(Math.round(performance.now() - t));
  }
  const median = (a) => [...a].sort((x, y) => x - y)[Math.floor(a.length / 2)];
  const rowsRendered = (html.match(/<tr /g) || []).length;
  const res = { results: n, sidecarKb: Math.round(text.length / 1024), parseMedianMs: median(parseMs), parseMs,
    renderMedianMs: median(renderMs), renderMs, htmlKb: Math.round(html.length / 1024), tableRowsRendered: rowsRendered };
  console.log(`[bench] spa ${n} results: parse median ${res.parseMedianMs} ms, first render median ${res.renderMedianMs} ms, `
    + `${rowsRendered} rows, ${res.htmlKb} KB of markup`);
  if (jsonOut) writeFileSync(jsonOut, JSON.stringify(res, null, 2) + '\n');
} finally {
  rmSync(work, { recursive: true, force: true });
}
