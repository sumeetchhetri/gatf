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
// compare.mjs -- Δ239: GATF next to the tool people would otherwise use, on one machine, against one app.
//
//   ui    GATF (seleasy) vs Playwright: the same sign-in + to-do steps, headless Chrome, wall clock of the whole run
//   api   GATF vs Postman/newman: the same N requests and value checks, wall clock of the whole run
//   load  GATF (perfConfig wperfk) vs k6: closed loop on GET /api/health, the tools' own throughput and latency
//
// Every tool runs once untimed (warm-up), then --runs times; a run counts only if it passed (all checks green, no
// load errors). Writes summary.json + summary.md, plus one log per run, to --out. Normally started by run.sh:
//
//   tools/bench/run.sh compare [ui] [api] [load] [--runs 5] [--label "..."] [--publish] [--require-all]
//
// Tools: Playwright and newman are installed at the pinned versions below into tools/bench/out/.tools (npm,
// git-ignored, nothing committed); k6 comes from PATH or BENCH_K6; Chrome from Selenium Manager / the "chrome" channel, or BENCH_CHROME
// for both; chromedriver from Selenium Manager or BENCH_CHROMEDRIVER; wperfk as GATF provisions it, or BENCH_WPERFK.
import { spawnSync, spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import * as fixture from './fixture.mjs';
import {
  apiSpec, driverMismatch, gatfApiCases, gatfLoadCase, looksLikeContainer, parseGatfPerf, parseGatfResults, parseK6Summary,
  parseNewman, parsePlaywright, postmanCollection, publishInto, redactPaths, renderMarkdown, runLabel, selScript, stats,
  UI_ITEMS,
} from './lib.mjs';

export const PINS = { '@playwright/test': process.env.BENCH_PLAYWRIGHT_VERSION || '1.65.1', newman: process.env.BENCH_NEWMAN_VERSION || '6.2.3' };

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, '../../..');
const PAGE = path.join(REPO, 'website/src/pages/benchmarks.md');

const DEFAULTS = { runs: 5, apiCases: 500, uiTests: 5, loadSeconds: 15, loadConnections: 10, loadThreads: 2 };

export function parseArgs(argv) {
  const o = { suites: [], quick: false, runs: 5, apiCases: 500, uiTests: 5, loadSeconds: 15, loadConnections: 10, loadThreads: 2,
    label: null, publish: false, requireAll: false, jar: null, out: null };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const next = () => {
      const v = argv[++i];
      if (v === undefined || v.startsWith('--')) throw new Error(`${a} needs a value`);
      return v;
    };
    if (a === '--runs') o.runs = Number(next());
    else if (a === '--jar') o.jar = next();
    else if (a === '--out') o.out = next();
    else if (a === '--label') o.label = next();
    else if (a === '--api-cases') o.apiCases = Number(next());
    else if (a === '--ui-tests') o.uiTests = Number(next());
    else if (a === '--load-seconds') o.loadSeconds = Number(next());
    else if (a === '--load-connections') o.loadConnections = Number(next());
    else if (a === '--load-threads') o.loadThreads = Number(next());
    else if (a === '--publish') o.publish = true;
    else if (a === '--require-all') o.requireAll = true;
    else if (a === '--quick') Object.assign(o, { quick: true, runs: 1, apiCases: 20, uiTests: 1, loadSeconds: 3 });
    else if (['ui', 'api', 'load'].includes(a)) { if (!o.suites.includes(a)) o.suites.push(a); }
    else throw new Error(`unknown argument ${a}`);
  }
  if (!o.suites.length) o.suites = ['ui', 'api', 'load'];
  // the page's table is the whole comparison: a subset (or a --quick smoke) would silently drop rows from it
  // and the page's Method text states the default sizes, so a published table must use them
  if (o.publish) {
    const d = DEFAULTS;
    const off = o.quick || o.suites.length !== 3 || o.runs < d.runs || o.apiCases !== d.apiCases || o.uiTests !== d.uiTests
      || o.loadSeconds !== d.loadSeconds || o.loadConnections !== d.loadConnections || o.loadThreads !== d.loadThreads;
    if (off) throw new Error('--publish needs all three suites, the default sizes, no --quick and --runs 5 or more');
  }
  if (!(o.runs >= 1)) throw new Error('--runs must be at least 1');
  if (o.loadThreads > o.loadConnections) o.loadThreads = o.loadConnections;   // the wrk family needs threads <= connections
  if (!o.jar || !fs.existsSync(o.jar)) throw new Error(`no GATF jar (--jar): ${o.jar}`);
  o.jar = path.resolve(o.jar);   // the GATF runs start in each suite's own directory
  if (!o.out) throw new Error('--out is required');
  return o;
}

const log = (s) => console.log(`[bench] ${s}`);

/** Runs a command to completion; resolves {code, ms, out}. Output goes to logFile. */
function run(cmd, args, { cwd, env, logFile, timeoutMs = 30 * 60_000 }) {
  return new Promise((resolve) => {
    const t = process.hrtime.bigint();
    const fd = fs.openSync(logFile, 'w');
    const p = spawn(cmd, args, { cwd, env: { ...process.env, ...env }, stdio: ['ignore', fd, fd] });
    const timer = setTimeout(() => p.kill('SIGKILL'), timeoutMs);
    let finished = false;
    const done = (code, signal) => {
      if (finished) return;
      finished = true;
      clearTimeout(timer);
      fs.closeSync(fd);
      resolve({ code: code === null ? `killed (${signal || 'timeout'})` : code, ms: Number(process.hrtime.bigint() - t) / 1e6, out: fs.readFileSync(logFile, 'utf8') });
    };
    p.on('error', (e) => { if (!finished) fs.writeSync(fd, String(e)); done(-1); });
    p.on('exit', (code, signal) => done(code, signal));
  });
}

function firstLine(cmd, args) {
  try {
    const r = spawnSync(cmd, args, { encoding: 'utf8', timeout: 30_000 });
    const s = ((r.stdout || '') + (r.stderr || '')).split('\n').map((x) => x.trim())
      .find((x) => x && !x.startsWith('Picked up'));
    return r.status === 0 && s ? s : null;
  } catch { return null; }
}

const readJson = (f) => { try { return JSON.parse(fs.readFileSync(f, 'utf8')); } catch { return null; } };
// the last few meaningful lines of a log: no JVM banners, no stack frames, no blank lines
const tail = (s, n = 3) => s.split('\n').map((x) => x.trim())
  .filter((x) => x && !x.startsWith('Picked up') && !/^at [\w$.]+\(/.test(x) && !/^\.\.\. \d+ more$/.test(x)
    && !/^(Report|JUnit|JSON|Log|Details):\s/.test(x))
  .slice(-n).join(' / ').slice(0, 300);

/** npm-installs the pinned Playwright and newman into toolsDir (idempotent). Returns null or the failure. */
function installNodeTools(toolsDir) {
  const want = Object.entries(PINS).map(([k, v]) => `${k}@${v}`);
  const have = want.every((s) => {
    const [name, ver] = [s.slice(0, s.lastIndexOf('@')), s.slice(s.lastIndexOf('@') + 1)];
    const pj = readJson(path.join(toolsDir, 'node_modules', name, 'package.json'));
    return pj && pj.version === ver;
  });
  if (have) return null;
  fs.mkdirSync(toolsDir, { recursive: true });
  const r = spawnSync('npm', ['install', '--no-audit', '--no-fund', '--prefix', toolsDir, ...want], { encoding: 'utf8' });
  return r.status === 0 ? null : `npm install failed: ${tail(r.stderr || r.stdout || '')}`;
}

/** Warm-up, then o.runs timed runs of one side. once(r) resolves {ok, note?, metrics:{name: number}}. */
async function measure(tool, o, once) {
  const w = await once('warmup');
  if (!w.ok) return { tool, status: 'failed', note: `warm-up failed: ${w.note || 'see logs'}`, metrics: {} };
  const samples = [];
  for (let r = 1; r <= o.runs; r++) {
    const s = await once(r);
    samples.push(s);
    log(`${tool} run ${r}/${o.runs}: ${s.ok ? Object.entries(s.metrics).map(([k, v]) => `${k}=${Math.round(v * 10) / 10}`).join(' ') : 'INVALID ' + (s.note || '')}`);
  }
  const ok = samples.filter((s) => s.ok);
  const names = Object.keys((ok[0] || {}).metrics || {});
  const metrics = Object.fromEntries(names.map((n) => [n, stats(ok.map((s) => s.metrics[n]))]));
  const notes = [...new Set(samples.map((s) => s.note).filter(Boolean))];
  return { tool, status: ok.length ? 'ok' : 'failed', note: notes.join('; ') || (ok.length < o.runs ? `${o.runs - ok.length} invalid run(s)` : ''),
    metrics, samples: samples.map((s) => ({ ok: s.ok, ...s.metrics })) };
}

const skipped = (tool, why) => ({ tool, status: 'skipped', note: why, metrics: {} });

// ---- suites -----------------------------------------------------------------------------------------------------

async function uiSuite(o, ctx) {
  const dir = path.join(o.out, 'ui');
  fs.mkdirSync(dir, { recursive: true });
  const url = `${ctx.base}/app`;
  const sides = [];

  // GATF: N copies of the script, one config, headless Chrome, trace off
  const scripts = [];
  for (let t = 0; t < o.uiTests; t++) {
    fs.writeFileSync(path.join(dir, `bench-${t}.sel`), selScript(url));
    scripts.push(`bench-${t}.sel`);
  }
  const driver = { name: 'chrome', arguments: '--headless=new', ...(process.env.BENCH_CHROMEDRIVER && { path: process.env.BENCH_CHROMEDRIVER }) };
  const gEnv = process.env.BENCH_CHROME ? { GATF_CHROME_BINARY: process.env.BENCH_CHROME } : {};
  // 6.0: two GATF sides: the default (a browser per script) and browserContexts: worker (one browser, a fresh
  // context per script), which is Playwright's model
  for (const [tool, extra, tag] of [['GATF', {}, ''], ['GATF (browserContexts: worker)', { browserContexts: 'worker' }, '-ctx']])
  sides.push(await measure(tool, o, async (r) => {
    const cfg = path.join(dir, `gatf-ui${tag}-${r}.json`);
    fs.writeFileSync(cfg, JSON.stringify({ testCaseDir: '.', outFilesDir: `out-gatf${tag}-${r}`, isSeleniumExecutor: true,
      seleniumScripts: scripts, autoWait: true, webFirstAssertions: true, enableTrace: false, seleniumDriverConfigs: [driver], ...extra }, null, 2));
    const x = await run('java', [...ctx.javaOpts, '-jar', o.jar, 'test', path.basename(cfg)], { cwd: dir, env: gEnv, logFile: path.join(dir, `gatf${tag}-${r}.log`) });
    const res = parseGatfResults(readJson(path.join(dir, `out-gatf${tag}-${r}`, 'gatf-results.json')));
    const ok = x.code === 0 && res.total === o.uiTests && res.passed === o.uiTests;
    let why = '';
    if (!ok) {
      let gl = '';
      try { gl = fs.readFileSync(path.join(dir, 'logs', 'gatf.log'), 'utf8'); } catch { /* no log */ }
      why = driverMismatch(gl) || tail(x.out);
    }
    return { ok, note: ok ? '' : `exit ${x.code}, ${res.passed ?? 0}/${o.uiTests} passed: ${why}`, metrics: { wallMs: x.ms } };
  }));

  // Playwright
  if (ctx.nodeToolsError) sides.push(skipped('Playwright', ctx.nodeToolsError));
  else {
    const pwDir = path.join(ctx.toolsDir, 'ui');   // under toolsDir, so the spec resolves @playwright/test
    fs.mkdirSync(pwDir, { recursive: true });
    for (const f of ['ui.spec.mjs', 'playwright.config.mjs']) fs.copyFileSync(path.join(HERE, 'suites', f), path.join(pwDir, f));
    const bin = path.join(ctx.toolsDir, 'node_modules', '.bin', 'playwright');
    sides.push(await measure('Playwright', o, async (r) => {
      const json = path.join(dir, `pw-${r}.json`);
      const x = await run(bin, ['test', '--config', path.join(pwDir, 'playwright.config.mjs')], { cwd: pwDir,
        env: { BENCH_APP_URL: url, BENCH_UI_TESTS: String(o.uiTests), BENCH_UI_ITEMS: JSON.stringify(UI_ITEMS), BENCH_PW_JSON: json }, logFile: path.join(dir, `pw-${r}.log`) });
      const res = parsePlaywright(readJson(json));
      const ok = x.code === 0 && res.passed === o.uiTests && res.failed === 0;
      return { ok, note: ok ? '' : `exit ${x.code}, ${res.passed ?? 0}/${o.uiTests} passed: ${tail(x.out)}`, metrics: { wallMs: x.ms } };
    }));
  }
  return { id: 'ui', title: `UI, ${o.uiTests} tests`, primary: 'wallMs', sides };
}

async function apiSuite(o, ctx) {
  const dir = path.join(o.out, 'api');
  fs.mkdirSync(path.join(dir, 'tests'), { recursive: true });
  const spec = apiSpec(o.apiCases);
  fs.writeFileSync(path.join(dir, 'tests', 'bench.json'), JSON.stringify(gatfApiCases(spec), null, 1));
  fs.writeFileSync(path.join(dir, 'bench.postman_collection.json'), JSON.stringify(postmanCollection(spec, ctx.base), null, 1));
  const sides = [];

  sides.push(await measure('GATF', o, async (r) => {
    const cfg = path.join(dir, `gatf-api-${r}.json`);
    fs.writeFileSync(cfg, JSON.stringify({ baseUrl: ctx.base + '/', testCaseDir: 'tests', outFilesDir: `out-gatf-${r}`, enabled: true }));
    const x = await run('java', [...ctx.javaOpts, '-jar', o.jar, 'test', path.basename(cfg)], { cwd: dir, logFile: path.join(dir, `gatf-${r}.log`) });
    const res = parseGatfResults(readJson(path.join(dir, `out-gatf-${r}`, 'gatf-results.json')));
    const ok = x.code === 0 && res.total === o.apiCases && res.failed === 0;
    return { ok, note: ok ? '' : `exit ${x.code}, ${res.passed ?? 0}/${o.apiCases} passed: ${tail(x.out)}`, metrics: { wallMs: x.ms } };
  }));

  if (ctx.nodeToolsError) sides.push(skipped('newman', ctx.nodeToolsError));
  else {
    const bin = path.join(ctx.toolsDir, 'node_modules', '.bin', 'newman');
    sides.push(await measure('newman', o, async (r) => {
      const json = path.join(dir, `newman-${r}.json`);
      const x = await run(bin, ['run', path.join(dir, 'bench.postman_collection.json'), '--reporters', 'json', '--reporter-json-export', json],
        { cwd: dir, logFile: path.join(dir, `newman-${r}.log`) });
      const res = parseNewman(readJson(json));
      const ok = x.code === 0 && res.requests === o.apiCases && res.failed === 0;
      return { ok, note: ok ? '' : `exit ${x.code}, ${res.failed ?? '?'} failures: ${tail(x.out)}`, metrics: { wallMs: x.ms } };
    }));
  }
  return { id: 'api', title: `API, ${o.apiCases} requests`, primary: 'wallMs', sides };
}

async function loadSuite(o, ctx) {
  const dir = path.join(o.out, 'load');
  fs.mkdirSync(path.join(dir, 'tests'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'tests', 'load.xml'), gatfLoadCase({ connections: o.loadConnections, threads: o.loadThreads, seconds: o.loadSeconds }));
  const sides = [];

  sides.push(await measure('GATF (wperfk)', o, async (r) => {
    const outDir = `out-gatf-${r}`;
    const cfg = path.join(dir, `gatf-load-${r}.json`);
    fs.writeFileSync(cfg, JSON.stringify({ baseUrl: ctx.base + '/', testCaseDir: 'tests', outFilesDir: outDir, enabled: true,
      ...(process.env.BENCH_WPERFK && { wperfkPath: process.env.BENCH_WPERFK }) }));
    const x = await run('java', [...ctx.javaOpts, '-jar', o.jar, 'test', path.basename(cfg)], { cwd: dir, logFile: path.join(dir, `gatf-${r}.log`) });
    const runDirs = fs.existsSync(path.join(dir, outDir)) ? fs.readdirSync(path.join(dir, outDir)).filter((d) => /^\d+$/.test(d)) : [];
    const perf = runDirs.map((d) => parseGatfPerf(readJson(path.join(dir, outDir, d, 'index.data.json')) || {})).find(Boolean);
    if (!perf) return { ok: false, note: `exit ${x.code}, no load result: ${tail(x.out)}`, metrics: {} };
    const engineNote = perf.tool && perf.tool !== 'wperfk' ? `engine ${perf.tool}, not wperfk` : '';
    const ok = x.code === 0 && perf.rps > 0 && perf.errors === 0 && !engineNote;
    return { ok, note: ok ? '' : engineNote || (x.code !== 0 ? `exit ${x.code}: ${tail(x.out)}` : `${perf.errors} errors`), metrics: { rps: perf.rps, p50Ms: perf.p50Ms, p99Ms: perf.p99Ms } };
  }));

  const k6 = process.env.BENCH_K6 || 'k6';
  if (!ctx.versions.k6) sides.push(skipped('k6', `k6 not found (${path.basename(k6)}); install it or set BENCH_K6`));
  else {
    sides.push(await measure('k6', o, async (r) => {
      const json = path.join(dir, `k6-${r}.json`);
      const x = await run(k6, ['run', '--quiet', '--summary-export', json, path.join(HERE, 'suites', 'load.k6.js')], { cwd: dir,
        env: { BENCH_BASE: ctx.base, BENCH_VUS: String(o.loadConnections), BENCH_SECONDS: String(o.loadSeconds) }, logFile: path.join(dir, `k6-${r}.log`) });
      const perf = parseK6Summary(readJson(json));
      if (!perf) return { ok: false, note: `exit ${x.code}, no summary: ${tail(x.out)}`, metrics: {} };
      const ok = x.code === 0 && perf.rps > 0 && perf.errors === 0;
      return { ok, note: ok ? '' : `exit ${x.code}, ${perf.errors} errors`, metrics: { rps: perf.rps, p50Ms: perf.p50Ms, p99Ms: perf.p99Ms } };
    }));
  }
  return { id: 'load', title: `Load, ${o.loadConnections} connections × ${o.loadSeconds} s`, primary: 'rps', sides };
}

// ---- main -------------------------------------------------------------------------------------------------------

/** The wperfk version: BENCH_WPERFK, else the copy GATF provisioned in ~/.gatf/tools/<platform>/wperfk. */
function wperfkVersion() {
  if (process.env.BENCH_WPERFK) return firstLine(process.env.BENCH_WPERFK, ['--version']);
  const root = path.join(os.homedir(), '.gatf', 'tools');
  let plats = [];
  try { plats = fs.readdirSync(root); } catch { /* none yet */ }
  for (const p of plats) {
    const b = path.join(root, p, 'wperfk', process.platform === 'win32' ? 'wperfk.exe' : 'wperfk');
    if (fs.existsSync(b)) return (firstLine(b, ['--version']) || '').replace(/^wperfk\s+/, '') || 'provisioned by GATF';
  }
  return 'provisioned by GATF on first run';
}

export async function main(argv) {
  const o = parseArgs(argv);
  fs.mkdirSync(o.out, { recursive: true });
  o.out = path.resolve(o.out);
  const toolsDir = process.env.BENCH_TOOLS_DIR || path.join(HERE, '..', 'out', '.tools');
  const needNode = o.suites.includes('ui') || o.suites.includes('api');
  const nodeToolsError = needNode ? installNodeTools(toolsDir) : null;
  const bin = (n) => path.join(toolsDir, 'node_modules', '.bin', n);
  const chrome = process.env.BENCH_CHROME || [   // 6.0: the usual install paths, so the version isn't n/a on macOS
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/usr/bin/google-chrome', '/usr/bin/google-chrome-stable']
    .find((c) => fs.existsSync(c)) || 'google-chrome';
  const jarVer = (/gatf-alldep-jar-(.+)\.jar$/.exec(path.basename(o.jar)) || [])[1] || path.basename(o.jar);
  const versions = {
    GATF: jarVer,
    Java: (firstLine('java', ['-version']) || '').replace(/^(\w+) version "([^"]+)".*/, '$1 $2') || null,
    Node: process.version,
    Chrome: o.suites.includes('ui') ? firstLine(chrome, ['--version']) : undefined,
    Playwright: o.suites.includes('ui') && !nodeToolsError ? (firstLine(bin('playwright'), ['--version']) || '').replace(/^Version /, '') || null : undefined,
    newman: o.suites.includes('api') && !nodeToolsError ? firstLine(bin('newman'), ['--version']) : undefined,
    k6: o.suites.includes('load') ? firstLine(process.env.BENCH_K6 || 'k6', ['version']) : undefined,
    wperfk: o.suites.includes('load') ? wperfkVersion() : undefined,
  };
  for (const k of Object.keys(versions)) if (versions[k] === undefined) delete versions[k];
  const readOr = (f) => { try { return fs.readFileSync(f, 'utf8'); } catch { return ''; } };
  const inContainer = looksLikeContainer((f) => fs.existsSync(f), readOr('/proc/1/cgroup'),
    readOr('/run/systemd/container').trim() || (/(?:^|\0)container=([^\0]+)/.exec(readOr('/proc/1/environ')) || [])[1] || process.env.container || '');
  const cpus = os.cpus();
  const summary = {
    label: runLabel(o.label, inContainer),
    startedAt: new Date().toISOString().replace(/\.\d+Z$/, 'Z'),
    runs: o.runs,
    machine: { cpuModel: (cpus[0] && cpus[0].model.trim()) || 'unknown', cpus: cpus.length, memGb: Math.round(os.totalmem() / 2 ** 30),
      os: `${os.type()} ${os.release()} ${os.arch()}`, container: inContainer },
    versions,
    workload: [
      o.suites.includes('ui') && `UI: ${o.uiTests} tests (sign in, add 3 items, check the counter), headless Chrome, serial, trace off`,
      o.suites.includes('api') && `API: ${o.apiCases} requests (half GET with 2 value checks, half POST with 2 value checks), serial`,
      o.suites.includes('load') && `Load: GET /api/health, ${o.loadConnections} connections / VUs, ${o.loadSeconds} s, no rate limit`,
      'all against one Node fixture app on 127.0.0.1, on the same machine as the tools',
    ].filter(Boolean).join('; '),
    suites: [],
  };
  const { server, port } = await fixture.start(0);
  const ctx = { base: `http://127.0.0.1:${port}`, toolsDir, nodeToolsError, versions,
    javaOpts: (process.env.BENCH_JAVA_OPTS || '').split(/\s+/).filter(Boolean) };
  try {
    for (const s of o.suites) {
      log(`suite ${s}`);
      summary.suites.push(await ({ ui: uiSuite, api: apiSuite, load: loadSuite })[s](o, ctx));
    }
  } finally {
    server.close();
  }
  for (const s of summary.suites) for (const x of s.sides) x.note = redactPaths(x.note, { repo: REPO, home: os.homedir(), out: o.out });
  fs.writeFileSync(path.join(o.out, 'summary.json'), JSON.stringify(summary, null, 2) + '\n');
  const md = renderMarkdown(summary);
  fs.writeFileSync(path.join(o.out, 'summary.md'), md);
  console.log('\n' + md);
  const notOk = summary.suites.flatMap((s) => s.sides.filter((x) => x.status !== 'ok').map((x) => `${s.id}/${x.tool}: ${x.status}`));
  if (notOk.length) log(`not measured: ${notOk.join(', ')}`);
  if (o.publish && o.requireAll && notOk.length) log('not published: --require-all and a side was not measured');   // 6.0
  else if (o.publish) {
    fs.writeFileSync(PAGE, publishInto(fs.readFileSync(PAGE, 'utf8'), summary));
    log(`published into ${path.relative(REPO, PAGE)}`);
  }
  log(`summary: ${path.join(o.out, 'summary.md')}`);
  return o.requireAll && notOk.length ? 1 : 0;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).then((code) => process.exit(code), (e) => { console.error(`[bench] ${e.message}`); process.exit(2); });
}
