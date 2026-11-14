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
// lib.mjs -- Δ239: the pure parts of the comparison bench (no processes, no network), tested by lib.test.mjs.
// Both sides of every suite are generated from one spec here, so GATF and the other tool send the same requests
// and check the same things.

/** Median of a non-empty array of numbers (upper median for an even count, like Bench.java). */
export function median(a) {
  if (!a.length) return null;
  const s = [...a].sort((x, y) => x - y);
  return s[Math.floor(s.length / 2)];
}

/** {median, min, max, runs} of the valid samples; null fields when there are none. */
export function stats(samples) {
  const v = samples.filter((x) => typeof x === 'number' && Number.isFinite(x));
  return { median: median(v), min: v.length ? Math.min(...v) : null, max: v.length ? Math.max(...v) : null, runs: v };
}

// ---- API suite: N requests, half GET with a value check, half POST with an echo check ------------------------

/** The API spec: n cases, alternating GET /api/items/<i> and POST /api/items {"n":i}. */
export function apiSpec(n) {
  const cases = [];
  for (let i = 0; i < n; i++) {
    if (i % 2 === 0) cases.push({ name: `get-${i}`, method: 'GET', path: `/api/items/${i}`, status: 200, checks: [['id', String(i)], ['ok', true]] });
    else cases.push({ name: `post-${i}`, method: 'POST', path: '/api/items', body: { n: i }, status: 201, checks: [['n', i], ['created', true]] });
  }
  return cases;
}

/** GATF JSON test cases for the spec (baseUrl comes from the config, so paths are relative). */
export function gatfApiCases(spec) {
  return spec.map((c, i) => {
    const t = { name: c.name, method: c.method, url: c.path.replace(/^\//, ''), expectedResCode: c.status, sequence: i + 1,
      expectedNodes: c.checks.map(([k, v]) => `${k},==,${v}`) };
    if (c.body) {
      t.headers = { 'Content-Type': 'application/json' };
      t.content = JSON.stringify(c.body);
    }
    return t;
  });
}

/** A Postman v2.1 collection for the spec, run by newman. Each request asserts its status and the same values. */
export function postmanCollection(spec, baseUrl) {
  const base = baseUrl.replace(/\/$/, '');
  return {
    info: { name: 'gatf-bench-api', schema: 'https://schema.getpostman.com/json/collection/v2.1.0/collection.json' },
    item: spec.map((c) => ({
      name: c.name,
      request: {
        method: c.method,
        url: base + c.path,
        header: c.body ? [{ key: 'Content-Type', value: 'application/json' }] : [],
        ...(c.body && { body: { mode: 'raw', raw: JSON.stringify(c.body) } }),
      },
      event: [{
        listen: 'test',
        script: { type: 'text/javascript', exec: [
          `pm.test('status', () => pm.response.to.have.status(${c.status}));`,
          'const j = pm.response.json();',
          ...c.checks.map(([k, v]) => `pm.test(${JSON.stringify(k)}, () => pm.expect(j[${JSON.stringify(k)}]).to.eql(${JSON.stringify(v)}));`),
        ] },
      }],
    })),
  };
}

// ---- UI suite: sign in, add items, check the counter ----------------------------------------------------------

/** The UI steps every tool runs, in order. */
export const UI_ITEMS = ['alpha', 'beta', 'gamma'];

/** The seleasy script for one UI test (the Playwright twin is ui.spec.mjs). */
export function selScript(appUrl, items = UI_ITEMS) {
  const lines = [
    '// Δ239 bench: sign in, add items, check the counter',
    'open chrome',
    `goto ${appUrl}`,
    "type 'bench' id@'user'",
    "type 'secret' id@'pass'",
    "click id@'signin'",
    "?? id@'welcome' text ='Welcome bench'",
  ];
  for (const it of items) lines.push(`type '${it}' id@'item'`, "click id@'add'");
  lines.push(`?? id@'count' text ='${items.length}'`);
  return lines.join('\n') + '\n';
}

// ---- load suite -------------------------------------------------------------------------------------------------

/** One GATF load case: wperfk on GET /api/health, the same shape as the k6 script (load.k6.js). */
export function gatfLoadCase({ connections, threads, seconds }) {
  return `<TestCases>
  <TestCase>
    <name>bench-health-load</name>
    <url>api/health</url>
    <method>GET</method>
    <expectedResCode>200</expectedResCode>
    <perfConfig>
      <type>wperfk</type>
      <connections>${connections}</connections>
      <threads>${threads}</threads>
      <durationSeconds>${seconds}</durationSeconds>
      <latency>true</latency>
    </perfConfig>
  </TestCase>
</TestCases>
`;
}

const num = (v) => (v === undefined || v === null || v === '' ? null : Number(v));

/** The engine result of a GATF load run, from <run>/index.data.json (PerfSummary's common keys). */
export function parseGatfPerf(indexData) {
  for (const rows of Object.values(indexData.testcaseReports || {})) {
    for (const r of rows || []) {
      const p = (r.perfResult || []).find((x) => x && x.rps !== undefined);
      if (p) {
        return { tool: p.tool || null, requests: num(p.total_requests), rps: num(p.rps), p50Ms: num(p.lat_p50_ms),
          p99Ms: num(p.lat_p99_ms), errors: (num(p.transport_errors) || 0) + (num(p.non_2xx) || 0) };
      }
    }
  }
  return null;
}

/** The same numbers from k6's --summary-export (run with --summary-trend-stats "avg,med,p(90),p(99),max"). */
export function parseK6Summary(s) {
  const m = (s && s.metrics) || {};
  const reqs = m.http_reqs || {}, dur = m.http_req_duration || {}, failed = m.http_req_failed || {};
  if (reqs.rate === undefined) return null;
  // http_req_failed is a Rate metric: "passes" counts requests for which "failed" was true
  return { tool: 'k6', requests: num(reqs.count), rps: num(reqs.rate), p50Ms: num(dur.med), p99Ms: num(dur['p(99)']),
    errors: num(failed.passes) || 0 };
}

/** Totals from GATF's gatf-results.json. */
export function parseGatfResults(r) {
  const s = (r && r.summary) || {};
  return { total: num(s.total), passed: num(s.passed), failed: num(s.failed) };
}

/** Totals from newman's JSON reporter. */
export function parseNewman(r) {
  const st = (r && r.run && r.run.stats) || {};
  return { requests: num(st.requests && st.requests.total), assertions: num(st.assertions && st.assertions.total),
    failed: (num(st.assertions && st.assertions.failed) || 0) + (num(st.requests && st.requests.failed) || 0) };
}

/** Totals from Playwright's JSON reporter. */
export function parsePlaywright(r) {
  const st = (r && r.stats) || {};
  return { passed: num(st.expected), failed: (num(st.unexpected) || 0) + (num(st.flaky) || 0) };
}

/** "chromedriver X does not match Chrome Y" when Selenium Manager logged a version mismatch, else null. */
export function driverMismatch(log) {
  const m = /chromedriver version \(([\d.]+)\)[^\n]*?detected chrome version \(([\d.]+)\)/.exec(log || '');
  if (!m || m[1].split('.')[0] === m[2].split('.')[0]) return null;
  return `chromedriver ${m[1]} does not match Chrome ${m[2]}; set BENCH_CHROMEDRIVER to a matching driver`;
}

// ---- environment ------------------------------------------------------------------------------------------------

/** True when the files a container runtime leaves behind are present (probe: path -> exists, cgroup text). */
export function looksLikeContainer(exists, cgroup = '', runtime = '') {
  // runtime: /run/systemd/container, or container= from PID 1's environment (set by docker, podman, systemd-nspawn)
  return exists('/.dockerenv') || exists('/run/.containerenv') || /docker|kubepods|containerd|lxc/.test(cgroup)
    || /\S/.test(runtime);
}

/** Replaces machine paths in a note (out dir, repo, home) so a published table carries none. */
export function redactPaths(note, { repo, home, out } = {}) {
  let s = String(note || '');
  for (const [p, as] of [[out, '<out>'], [repo, '<repo>'], [home, '~']]) if (p && p.length > 1) s = s.split(p).join(as);
  return s;
}

/** The label the numbers carry: an explicit --label wins, a container is "container, indicative". */
export function runLabel(explicit, inContainer) {
  if (explicit) return explicit;
  return inContainer ? 'container, indicative' : 'this machine';
}

// ---- summary ----------------------------------------------------------------------------------------------------

const fmt = (v, unit = '') => (v === null || v === undefined ? '—' : `${Math.round(v * 10) / 10}${unit}`);

/** The markdown table rows for a summary (also what --publish writes into the website page). */
export function renderTable(summary) {
  const out = ['| Suite | Tool | Metric | Median | Min – max | Valid runs | Note |', '|---|---|---|---|---|---|---|'];
  for (const suite of summary.suites) {
    for (const side of suite.sides) {
      const metrics = side.metrics && Object.keys(side.metrics).length ? side.metrics : { [suite.primary]: null };
      for (const [name, st] of Object.entries(metrics)) {
        const unit = name.endsWith('Ms') ? ' ms' : name === 'rps' ? ' req/s' : '';
        const label = METRIC_LABELS[name] || name;
        const range = st && st.min !== null ? `${fmt(st.min, unit)} – ${fmt(st.max, unit)}` : '—';
        const valid = st ? `${st.runs.length}/${summary.runs}` : `0/${summary.runs}`;
        out.push(`| ${cell(suite.title)} | ${cell(side.tool)} | ${label} | ${st ? fmt(st.median, unit) : '—'} | ${range} | ${valid} | ${cell(side.note)} |`);
      }
    }
  }
  return out.join('\n');
}

/** A table cell: no pipes or line breaks, which would add columns or rows. */
const cell = (v) => String(v ?? '').replace(/[|\r\n]+/g, ' ').trim();

const METRIC_LABELS = { wallMs: 'wall clock, whole run', rps: 'throughput', p50Ms: 'latency p50', p99Ms: 'latency p99' };

/** The whole summary.md: label, machine, versions, then the table. */
export function renderMarkdown(summary) {
  const m = summary.machine;
  const lines = [
    `# GATF comparison bench (${summary.label})`,
    '',
    `Run ${summary.startedAt} · ${summary.runs} timed runs per tool after one untimed warm-up · medians.`,
    '',
    `**Machine:** ${m.cpuModel} × ${m.cpus} · ${m.memGb} GB · ${m.os}`,
    '',
    `**Versions:** ${Object.entries(summary.versions).map(([k, v]) => `${k} ${v || 'n/a'}`).join(' · ')}`,
    '',
    `**Workload:** ${summary.workload}`,
    '',
    renderTable(summary),
    '',
  ];
  return lines.join('\n');
}

export const TABLE_START = '<!-- bench:table:start -->';
export const TABLE_END = '<!-- bench:table:end -->';

/** Replaces the block between the bench markers of a page with the summary's markdown. */
export function publishInto(page, summary) {
  const a = page.indexOf(TABLE_START), b = page.indexOf(TABLE_END);
  if (a < 0 || b < a) throw new Error(`page has no ${TABLE_START} … ${TABLE_END} block`);
  const body = renderMarkdown(summary).replace(/^# .*\n\n/, () => `**${cell(summary.label)}.** `);   // a function: no $-patterns
  return page.slice(0, a + TABLE_START.length) + '\n\n' + body + '\n' + page.slice(b);
}
