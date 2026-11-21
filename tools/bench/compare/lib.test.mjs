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
// lib.test.mjs -- Δ239: node --test tools/bench/compare/lib.test.mjs (also runs the fixture in-process).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import * as fixture from './fixture.mjs';
import {
  apiSpec, driverMismatch, gatfApiCases, gatfLoadCase, looksLikeContainer, median, parseGatfPerf, parseGatfResults, parseK6Summary,
  parseNewman, parsePlaywright, postmanCollection, publishInto, redactPaths, renderMarkdown, renderTable, runLabel, selScript,
  stats, TABLE_END, TABLE_START, UI_ITEMS,
} from './lib.mjs';
import { parseArgs } from './compare.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));

test('median and stats: upper median, invalid samples dropped', () => {
  assert.equal(median([5, 1, 3]), 3);
  assert.equal(median([4, 1, 3, 2]), 3);
  assert.equal(median([]), null);
  assert.deepEqual(stats([3, null, 1, NaN, 2]), { median: 2, min: 1, max: 3, runs: [3, 1, 2] });
  assert.deepEqual(stats([]), { median: null, min: null, max: null, runs: [] });
});

test('API spec: both tools get the same requests and the same checks', () => {
  const spec = apiSpec(4);
  const g = gatfApiCases(spec);
  const p = postmanCollection(spec, 'http://127.0.0.1:1/');
  assert.equal(g.length, 4);
  assert.equal(p.item.length, 4);
  assert.deepEqual(g[0], { name: 'get-0', method: 'GET', url: 'api/items/0', expectedResCode: 200, sequence: 1, expectedNodes: ['id,==,0', 'ok,==,true'] });
  assert.deepEqual(g[1].headers, { 'Content-Type': 'application/json' });
  assert.equal(g[1].content, '{"n":1}');
  assert.deepEqual(g[1].expectedNodes, ['n,==,1', 'created,==,true']);
  assert.equal(p.item[1].request.url, 'http://127.0.0.1:1/api/items');   // no double slash
  assert.equal(p.item[1].request.body.raw, '{"n":1}');
  const exec = p.item[1].event[0].script.exec.join('\n');
  assert.match(exec, /have\.status\(201\)/);
  assert.match(exec, /j\["n"\]\)\.to\.eql\(1\)/);
  assert.match(exec, /j\["created"\]\)\.to\.eql\(true\)/);
  assert.equal(p.item[0].request.body, undefined);   // GET sends no body
});

test('API spec checks hold against the fixture (what both tools assert is true of the app)', async () => {
  const { server, port } = await fixture.start(0);
  try {
    for (const c of apiSpec(6)) {
      const r = await fetch(`http://127.0.0.1:${port}${c.path}`, { method: c.method,
        ...(c.body && { body: JSON.stringify(c.body), headers: { 'Content-Type': 'application/json' } }) });
      assert.equal(r.status, c.status, c.name);
      const j = await r.json();
      for (const [k, v] of c.checks) assert.deepEqual(j[k], v, `${c.name} ${k}`);
    }
    const h = await fetch(`http://127.0.0.1:${port}/api/health`);
    assert.deepEqual(await h.json(), { ok: true });
    assert.equal((await fetch(`http://127.0.0.1:${port}/nope`)).status, 404);
    const bad = await fetch(`http://127.0.0.1:${port}/api/items`, { method: 'POST', body: '{', headers: { 'Content-Type': 'application/json' } });
    assert.equal(bad.status, 400);
    const app = await (await fetch(`http://127.0.0.1:${port}/app`)).text();
    for (const id of ['user', 'pass', 'signin', 'welcome', 'item', 'add', 'count']) assert.match(app, new RegExp(`id="${id}"`));
  } finally {
    server.close();
  }
});

test('seleasy script: same steps as the Playwright spec, and it parses as written', () => {
  const s = selScript('http://127.0.0.1:9/app');
  assert.match(s, /^\/\/ /);
  assert.match(s, /\nopen chrome\ngoto http:\/\/127\.0\.0\.1:9\/app\n/);
  assert.match(s, /\?\? id@'welcome' text ='Welcome bench'/);
  assert.equal((s.match(/click id@'add'/g) || []).length, 3);
  assert.match(s, /\?\? id@'count' text ='3'\n$/);
  // the Playwright twin uses the same ids, credentials and items
  const spec = fs.readFileSync(path.join(HERE, 'suites', 'ui.spec.mjs'), 'utf8');
  for (const x of ['#user', '#pass', '#signin', '#welcome', '#item', '#add', '#count', "'bench'", "'secret'", 'BENCH_UI_ITEMS', 'Welcome bench']) {
    assert.ok(spec.includes(x), x);
  }
  // the spec's fallback list is the same as UI_ITEMS
  assert.ok(spec.includes(`'${JSON.stringify(UI_ITEMS)}'`), 'fallback items');
});

test('load case: wperfk, the requested shape', () => {
  const x = gatfLoadCase({ connections: 10, threads: 2, seconds: 15 });
  assert.match(x, /<type>wperfk<\/type>/);
  assert.match(x, /<connections>10<\/connections>/);
  assert.match(x, /<threads>2<\/threads>/);
  assert.match(x, /<durationSeconds>15<\/durationSeconds>/);
  assert.match(x, /<url>api\/health<\/url>/);
  assert.doesNotMatch(x, /<rate>/);   // closed loop, like the k6 script
  const k6 = fs.readFileSync(path.join(HERE, 'suites', 'load.k6.js'), 'utf8');
  assert.match(k6, /\/api\/health/);
  assert.match(k6, /'p\(99\)'/);
});

test('result parsers', () => {
  const idx = { testcaseReports: { 'load.xml': [{ perfResult: [{ tool: 'wperfk', total_requests: 1000, rps: 66.6, lat_p50_ms: 1.2, lat_p99_ms: 9.5, transport_errors: 1, non_2xx: 2 }] }] } };
  assert.deepEqual(parseGatfPerf(idx), { tool: 'wperfk', requests: 1000, rps: 66.6, p50Ms: 1.2, p99Ms: 9.5, errors: 3 });
  assert.equal(parseGatfPerf({ testcaseReports: { a: [{ perfResult: [] }] } }), null);
  assert.equal(parseGatfPerf({}), null);

  const k6 = { metrics: { http_reqs: { count: 500, rate: 33.3 }, http_req_duration: { med: 2, 'p(99)': 7.5 }, http_req_failed: { passes: 0, fails: 500, value: 0 } } };
  assert.deepEqual(parseK6Summary(k6), { tool: 'k6', requests: 500, rps: 33.3, p50Ms: 2, p99Ms: 7.5, errors: 0 });
  assert.equal(parseK6Summary({ metrics: {} }), null);
  assert.equal(parseK6Summary(null), null);

  assert.deepEqual(parseGatfResults({ summary: { total: 5, passed: 4, failed: 1 } }), { total: 5, passed: 4, failed: 1 });
  assert.deepEqual(parseGatfResults(null), { total: null, passed: null, failed: null });
  assert.deepEqual(parseNewman({ run: { stats: { requests: { total: 4, failed: 0 }, assertions: { total: 12, failed: 1 } } } }), { requests: 4, assertions: 12, failed: 1 });
  assert.deepEqual(parsePlaywright({ stats: { expected: 5, unexpected: 0, flaky: 1 } }), { passed: 5, failed: 1 });
  assert.deepEqual(parsePlaywright(null), { passed: null, failed: 0 });
});

test('driver mismatch: named from the Selenium Manager warning, only across major versions', () => {
  const log = 'WARN SeleniumManager - The chromedriver version (147.0.7727.24) detected in PATH at /x might not be compatible with the detected chrome version (153.0.8010.12); currently, ...';
  assert.equal(driverMismatch(log), 'chromedriver 147.0.7727.24 does not match Chrome 153.0.8010.12; set BENCH_CHROMEDRIVER to a matching driver');
  assert.equal(driverMismatch(log.replace('147.0.7727.24', '153.0.8010.36')), null);
  assert.equal(driverMismatch('nothing here'), null);
  assert.equal(driverMismatch(undefined), null);
});

test('container detection and the label', () => {
  const none = () => false;
  assert.equal(looksLikeContainer(none, '0::/'), false);
  assert.equal(looksLikeContainer((f) => f === '/.dockerenv'), true);
  assert.equal(looksLikeContainer((f) => f === '/run/.containerenv'), true);
  assert.equal(looksLikeContainer(none, '0::/kubepods/besteffort/pod1'), true);
  assert.equal(looksLikeContainer(none, '0::/', 'docker'), true);    // /run/systemd/container or container= (cgroup v2)
  assert.equal(looksLikeContainer(none, '0::/', ''), false);
  assert.equal(runLabel(null, true), 'container, indicative');
  assert.equal(runLabel(null, false), 'this machine');
  assert.equal(runLabel('reference box', true), 'reference box');
});

function sample() {
  return {
    label: 'container, indicative', startedAt: '2026-11-27T06:00:00Z', runs: 5,
    machine: { cpuModel: 'CPU X', cpus: 2, memGb: 8, os: 'Linux 6 x64' },
    versions: { GATF: '6.0.0', k6: null }, workload: 'w',
    suites: [
      { id: 'api', title: 'API, 500 requests', primary: 'wallMs', sides: [
        { tool: 'GATF', status: 'ok', note: '', metrics: { wallMs: { median: 1500.4, min: 1400, max: 1600, runs: [1400, 1500.4, 1600, 1550, 1450] } } },
        { tool: 'newman', status: 'ok', note: '1 invalid run(s)', metrics: { wallMs: { median: 900, min: 850, max: 950, runs: [850, 900, 950, 920] } } },
      ] },
      { id: 'load', title: 'Load', primary: 'rps', sides: [{ tool: 'k6', status: 'skipped', note: 'k6 not found', metrics: {} }] },
    ],
  };
}

test('table: one row per metric, skipped sides keep a row with their reason', () => {
  const t = renderTable(sample()).split('\n');
  assert.equal(t.length, 5);
  assert.equal(t[2], '| API, 500 requests | GATF | wall clock, whole run | 1500.4 ms | 1400 ms – 1600 ms | 5/5 |  |');
  assert.equal(t[3], '| API, 500 requests | newman | wall clock, whole run | 900 ms | 850 ms – 950 ms | 4/5 | 1 invalid run(s) |');
  assert.equal(t[4], '| Load | k6 | throughput | — | — | 0/5 | k6 not found |');
  const md = renderMarkdown(sample());
  assert.match(md, /^# GATF comparison bench \(container, indicative\)/);
  assert.match(md, /CPU X × 2 · 8 GB/);
  assert.match(md, /k6 n\/a/);
});

test('publishInto replaces only the marked block, and refuses a page without it', () => {
  const page = `---\ntitle: B\n---\n\nintro\n\n${TABLE_START}\nold\n${TABLE_END}\n\nafter\n`;
  const out = publishInto(page, sample());
  assert.ok(out.startsWith('---\ntitle: B\n---\n\nintro\n\n' + TABLE_START + '\n\n**container, indicative.** Run '));
  assert.ok(out.endsWith(`${TABLE_END}\n\nafter\n`));
  assert.ok(!out.includes('\nold\n'));
  assert.ok(!out.includes('# GATF comparison bench'));   // no second h1 inside the page
  assert.equal(publishInto(out, sample()), out);       // idempotent
  assert.throws(() => publishInto('no markers', sample()), /no <!-- bench:table:start -->/);
});

test('notes: machine paths redacted, table cells cannot add columns, a $ in the label is literal', () => {
  assert.equal(redactPaths('Unable to access jarfile /home/u/gatf/x.jar; log /home/u/gatf/tools/bench/out/1/api/gatf.log; /home/u/bin/k6',
    { repo: '/home/u/gatf', home: '/home/u', out: '/home/u/gatf/tools/bench/out/1' }),
  'Unable to access jarfile <repo>/x.jar; log <out>/api/gatf.log; ~/bin/k6');
  assert.equal(redactPaths(undefined, {}), '');
  const s = sample();
  s.suites[0].sides[0].tool = 'GA|TF';
  s.suites[0].title = 'API\n500';
  assert.ok(renderTable(s).split('\n')[2].startsWith('| API 500 | GA TF | '));
  s.label = 'cost $& here';
  const page = `x\n${TABLE_START}\n${TABLE_END}\n`;
  assert.ok(publishInto(page, s).includes('**cost $& here.** Run '));
});

test('arguments: --publish only for the full default bench; values required; suites deduped; jar resolved', () => {
  const jar = path.relative(process.cwd(), fileURLToPath(import.meta.url));   // any existing file stands in for the jar
  const base = ['--jar', jar, '--out', '/tmp/x'];
  const o = parseArgs([...base, 'api', 'api', 'ui']);
  assert.deepEqual(o.suites, ['api', 'ui']);
  assert.ok(path.isAbsolute(o.jar));
  assert.equal(parseArgs([...base, '--publish']).publish, true);
  for (const bad of [['--quick', '--runs', '5', '--publish'], ['api', 'api', 'api', '--publish'], ['--api-cases', '10', '--publish'],
    ['--ui-tests', '2', '--publish'], ['--load-seconds', '3', '--publish'], ['--runs', '3', '--publish']]) {
    assert.throws(() => parseArgs([...base, ...bad]), /--publish needs/, bad.join(' '));
  }
  assert.throws(() => parseArgs([...base, '--label']), /--label needs a value/);
  assert.throws(() => parseArgs([...base, '--label', '--publish']), /--label needs a value/);
  assert.throws(() => parseArgs([...base, 'nope']), /unknown argument/);
  assert.throws(() => parseArgs(['--jar', '/no/such.jar', '--out', '/tmp/x']), /no GATF jar/);
});

test('the website page carries the markers', () => {
  const page = fs.readFileSync(path.join(HERE, '../../../website/src/pages/benchmarks.md'), 'utf8');
  assert.ok(page.indexOf(TABLE_START) > 0 && page.indexOf(TABLE_END) > page.indexOf(TABLE_START));
});
