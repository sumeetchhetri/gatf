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
// Client for the read-only JSON API (Phase 3.x) exposed by GatfApiHandler at /api.
// These endpoints are additive over the legacy console handlers; writes still go through
// the classic config-tool at "/". Absolute paths so they resolve regardless of the /app base.
import { adoptUrlTokenFromLocation, withTokenParam } from './urlToken';
import type { PickRaw, RankReply } from './trace/picker';

export interface ReportArtifact {
  name: string;
  url: string;
  size: number;
  modified: number;
  // 'API' | 'Selenium' | 'Load' — classified from the .data.json type by the backend
  type?: string;
  // display label: the run folder (raw index.html filename stripped)
  label?: string;
  dataUrl?: string;
  // trace bundles produced by this run (attached to the run's single report row)
  traces?: ReportArtifact[];
}
export interface ReportsIndex {
  dir: string;
  reports: ReportArtifact[];
}
export interface ConfigInfo {
  name: string; // relative path used as the ?config= value
  file: string; // basename
  source: string; // 'root' | 'configs'
  size: number;
  modified: number;
}
export interface ConfigsIndex {
  configs: ConfigInfo[];
}

// ---- report data (from the <report>.data.json sidecars ReportHandler writes) ----
// selenium summary tree: node -> runs[] -> test -> browser -> subtests[]
// each subtest is an Object[] = [name, href, status, error, time]
export type SeleniumSubtest = (string | number | null)[];
export type SeleniumRun = Record<string, Record<string, SeleniumSubtest[]>>;
export interface SeleniumSummaryData {
  type: 'selenium-summary';
  sessionId: number;
  attempt: number;
  testsMap: Record<string, SeleniumRun[]>;
  sinfoMap?: Record<string, unknown>;
  degraded?: Record<string, string>; // Δ216: CDP features off in this run (feature -> "method: why")
}
export interface SeleniumTestData {
  type: 'selenium-test';
  selFileName: string;
  selCode: string;
  javaFileName: string;
  javaCode: string;
  logs: unknown;
  status: boolean;
  tracePath: string | null;
  // Q3: report-relative failure screenshot (<report>-failure.png); absent on passing tests and older reports
  screenshot?: string | null;
  // Q9/Q10: performance budgets + passive security findings from the script's trace
  checks?: TraceChecks | null;
}
export interface BudgetResult {
  metric: string;
  budget: string;
  actual: number | null;
  display: string | null;
  outcome: 'pass' | 'breach' | 'not_measured';
  message: string;
}
export interface SecurityFinding {
  severity: 'high' | 'medium' | 'low' | string;
  rule: string;
  page: string;
  url: string | null;
  message: string;
}
export interface TraceChecks {
  budgets: BudgetResult[];
  security: SecurityFinding[] | null; // null = security checks off
  failure: string | null;
  // M10: one report per `a11y check` step
  a11y?: A11yResult[];
}
// ---- M13: plugins (GET /api/plugins) ----
export interface PluginInfo {
  name: string;
  kind: 'builtin' | 'plugins.txt' | 'sdk' | string;
  summary: string | null;
  usage?: string[];
  args: { name: string; doc?: string | null; required?: boolean }[];
  examples: string[];
  source?: string | null;
}
// ---- M10: accessibility (axe-core via `a11y check`), as A11yReport maps it ----
export interface A11yNode {
  target: string; // CSS selector; iframe / shadow hops joined with " >>> "
  html: string | null;
  summary: string | null;
}
export interface A11yViolation {
  id: string;
  impact: 'minor' | 'moderate' | 'serious' | 'critical' | string;
  help: string;
  description?: string;
  helpUrl?: string;
  tags?: string[];
  nodes: A11yNode[];
}
export interface A11yResult {
  url: string | null;
  browser?: string | null;
  minImpact: string;
  failed: boolean;
  counts: Record<string, number>;
  passes: number;
  incomplete: number;
  violations: A11yViolation[];
}
export interface SeleniumFinalData {
  type: 'selenium-final';
  sessionId: number;
  attempt: number;
  indexes: Record<string, Record<string, string>>;
  dt: string;
  degraded?: Record<string, string>; // Δ221: the run's CDP features off, node ones as FEATURE@node (feature -> "method: why")
}

// ---- API-test report ----
export interface TestGroupStats {
  sourceFile: string;
  baseUrl?: string;
  executionTime: number;
  totalTestCount: number;
  failedTestCount: number;
  skippedTestCount: number;
  totalRuns: number;
  failedRuns: number;
}
export interface TestSuiteStats {
  totalTestCount: number;
  failedTestCount: number;
  skippedTestCount: number;
  warnedTestCount?: number; // 6.0: UI tests that passed with a warn checkpoint
  totalRuns: number;
  failedRuns: number;
  totalSuiteRuns: number;
  totalUserSuiteRuns: number;
  executionTime: number;
  actualExecutionTime: number;
  groupStats: TestGroupStats[];
}
export interface TestCaseStat {
  identifier: string;
  sourceFileName: string;
  workflowName: string;
  testCaseName: string;
  executionTime: number;
  status: string;
}
export interface TestCaseReport {
  workflowName?: string;
  testIdentifier?: string;
  url?: string;
  actualUrl?: string;
  method?: string;
  status: string;
  responseStatusCode?: string | number;
  executionTime?: number;
  averageExecutionTime?: number;
  numberOfRuns?: number;
  error?: string;
  errorText?: string;
  failureReason?: string;
  requestContent?: string;
  requestContentType?: string;
  requestHeaders?: string;
  responseContent?: string;
  responseContentType?: string;
  responseHeaders?: string;
  resHeaders?: string;
  curlCmd?: string;
  serverLogs?: string;
  dbChecks?: DbCheck[]; // Δ185
  [k: string]: unknown;
}
export interface ApiReportData {
  type: 'api-report';
  suiteStats: TestSuiteStats;
  testcaseStats: TestCaseStat[];
  testcaseReports: Record<string, TestCaseReport[]>;
  compareStats?: Record<string, unknown>;
}
export interface ApiIndexData {
  type: 'api-index';
  suiteStats: TestSuiteStats;
  testcaseStats: TestCaseStat[];
}

// ---- load-test report ----
export interface LoadTestResource {
  title: string;
  url: string;
}
export interface LoadReportData {
  type: 'load-report';
  suiteStats: TestSuiteStats;
  loadTestResources?: LoadTestResource[];
  nodes?: string[];
  nodeurls?: string[];
}
export interface DistributedLoadData {
  type: 'load-distributed';
  suiteStats: TestSuiteStats[];
  nodes: string[];
  loadTestResources?: LoadTestResource[][];
}

// ---- test-analysis (percentile) report ----
// each entry is [90th, 50th] ms
export interface TAReportData {
  type: 'ta-report';
  testcaseTAReports: Record<string, number[]>;
  runTAReports: Record<string, number[]>;
}
// ---- merged report (gatf merge-reports, M7) ----
export interface RunSummary {
  total: number;
  passed: number;
  failed: number;
  warned?: number; // 6.0
  flaky: number;
  skipped: number;
  softFailures?: number;
  durationMs: number;
  workers?: number;
  shard?: string | null;
  shards?: number;
  // Δ175: a matrix row's own summary (matrixRow, matrixLabel), and the merged matrix run (matrix)
  matrixRow?: string;
  matrixLabel?: string;
  exitCode?: number;
  matrix?: MatrixRunSummary;
}
// Δ175: gatf test --matrix: summary.matrix of the merged gatf-results.json / index.data.json
export interface MatrixRunSummary {
  mode: 'cartesian' | 'zip' | 'pairwise';
  total: number;
  axes: string[];
  idColumn?: string;
  rows: { matrixRow: string; label: string; profile?: string; browser?: string; axes?: Record<string, string>; row?: string; dir: string; exitCode: number }[];
  // Δ218: every combination (pairwise, or with exclude / require), what the rules dropped, the pairwise seed
  cartesian?: number;
  excluded?: number;
  seed?: number;
}
export interface MergedShard {
  name: string;
  source: string;
  summary: RunSummary | null;
  // dataUrl is relative to the merged report's folder
  reports: { label: string; dataUrl: string; reportType?: string | null }[];
}
export interface MergedIndexData {
  type: 'merged-index';
  generated: number;
  summary: RunSummary;
  results: string;
  shards: MergedShard[];
  flaky: string[];
  failures: { title: string; error: string | null; shard: string }[];
}
export type ReportData =
  | MergedIndexData
  | SeleniumSummaryData
  | SeleniumTestData
  | SeleniumFinalData
  | ApiReportData
  | ApiIndexData
  | LoadReportData
  | DistributedLoadData
  | TAReportData
  | ({ type: string } & Record<string, unknown>);

export interface TestFile {
  name: string;
  path: string;
  size: number;
  modified: number;
  kind: 'sel' | 'xml' | 'other';
}
export interface TestFilesIndex {
  dir: string;
  files: TestFile[];
}

export interface TestFileContent {
  path: string;
  kind: string;
  size: number;
  truncated: boolean;
  content: string;
}

export interface ConfigResponse {
  testDir: string | null;
  outDir: string | null;
  config: Record<string, unknown>;
}

// ---- test files (Slice C) ----
// GET /testcasefiles → [[relativePath, attrBase64], ...]. relativePath IS the testcaseFileName the
// /testcases + /testcasefiles CRUD endpoints expect (relative to the configured test-case dir).
export type TestcaseFileEntry = { path: string; attr: string };
// A .sel parse error detail from a failed save: [_, lineNo, lineText, message].
export type SelParseError = (string | number | null)[];
export type SaveSelResult = { ok: true } | { ok: false; errors: SelParseError[]; message?: string };
// Structured API test case (subset we render; the full TestCase has many more fields).
export interface ApiTestCase {
  name?: string;
  url?: string;
  method?: string;
  secure?: boolean;
  [k: string]: unknown;
}

function authToken(): string {
  try {
    return sessionStorage.getItem('token') || '';
  } catch {
    return '';
  }
}
// Append ?token= like the classic config-tool's $.ajaxPrefilter, so the shell works when auth is on.
const ACTIVE_CONFIG_KEY = 'gatf.activeConfig';
let activeConfig: string | null = (() => {
  try {
    const v = localStorage.getItem(ACTIVE_CONFIG_KEY);
    return v && v.trim() ? v : null;
  } catch {
    return null;
  }
})();
export function setActiveConfig(c: string | null) {
  activeConfig = c && c.trim() ? c : null;
  try {
    if (activeConfig) localStorage.setItem(ACTIVE_CONFIG_KEY, activeConfig);
    else localStorage.removeItem(ACTIVE_CONFIG_KEY);
  } catch {
    /* localStorage unavailable — persistence is best-effort */
  }
}
export function getActiveConfig(): string | null {
  return activeConfig;
}

function withTok(url: string): string {
  let u = url;
  const t = authToken();
  if (t) u = u + (u.indexOf('?') === -1 ? '?' : '&') + 'token=' + encodeURIComponent(t);
  if (activeConfig) u = u + (u.indexOf('?') === -1 ? '?' : '&') + 'config=' + encodeURIComponent(activeConfig);
  return u;
}

export interface LiveFrame {
  seq: number;
  ts: number;
  ended: boolean;
  blob: Blob;
}
// M15: 200 = a newer frame (image/jpeg + X-Frame-Seq/Ts/Ended), 204 = nothing newer
async function liveFrameReq(file: string, after: number): Promise<LiveFrame | null> {
  const r = await fetch(withTok('/api/live?file=' + encodeURIComponent(file) + '&after=' + after));
  if (r.status === 204) return null;
  if (!r.ok) throw new Error(`HTTP ${r.status} for /api/live`);
  return {
    seq: Number(r.headers.get('X-Frame-Seq') ?? 0),
    ts: Number(r.headers.get('X-Frame-Ts') ?? 0),
    ended: r.headers.get('X-Frame-Ended') === 'true',
    blob: await r.blob(),
  };
}

async function getJson<T>(url: string): Promise<T> {
  const r = await fetch(withTok(url), { headers: { Accept: 'application/json' } });
  if (!r.ok) throw new Error(`HTTP ${r.status} for ${url}`);
  return (await r.json()) as T;
}

// ---- auth / login (Slice E) ----
// The classic gates on GET /misc: a 401 there means auth is enabled and the token is missing/stale.
// Login is POST /login (form-encoded) → {token}, stored in sessionStorage and appended as ?token= by withTok.
async function probeAuth(): Promise<'ok' | 'auth' | 'error'> {
  try {
    const r = await fetch(withTok('/misc'), { headers: { Accept: 'application/json' } });
    if (r.status === 401) return 'auth';
    return r.ok ? 'ok' : 'error'; // other failures don't force a login wall
  } catch {
    return 'error';
  }
}
async function loginReq(username: string, password: string): Promise<{ ok: boolean; error?: string }> {
  try {
    const r = await fetch('/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded', Accept: 'application/json' },
      body: 'username=' + encodeURIComponent(username) + '&password=' + encodeURIComponent(password),
    });
    if (!r.ok) return { ok: false, error: r.status === 401 ? 'Invalid username or password' : `HTTP ${r.status}` };
    const d = (await r.json()) as { token?: string };
    if (d && d.token) {
      sessionStorage.setItem('token', String(d.token));
      return { ok: true };
    }
    return { ok: false, error: 'No token returned' };
  } catch (e) {
    return { ok: false, error: (e as Error).message };
  }
}

async function getText(url: string): Promise<string> {
  const r = await fetch(withTok(url), { headers: { Accept: 'text/plain, application/json' } });
  if (!r.ok) throw new Error(`HTTP ${r.status} for ${url}`);
  return r.text();
}

// POST JSON to a legacy handler (e.g. /configure). On failure, surface the server's error text
// (the config-tool returns a plain-text/JSON error body with a 400).
async function postJson<T>(url: string, body: unknown): Promise<T> {
  const r = await fetch(withTok(url), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify(body),
  });
  const text = await r.text();
  if (!r.ok) {
    let msg = text;
    try {
      const j = JSON.parse(text);
      msg = (j && (j.message || j.error)) || text;
    } catch {
      /* plain text */
    }
    throw new Error(msg || `HTTP ${r.status}`);
  }
  try {
    return JSON.parse(text) as T;
  } catch {
    return text as unknown as T;
  }
}

// Generic write to a legacy handler (create/rename/delete). Surfaces the server error text.
async function sendReq(
  method: string,
  url: string,
  body?: BodyInit,
  contentType?: string,
  extraHeaders?: Record<string, string>,
): Promise<string> {
  const headers: Record<string, string> = { Accept: 'application/json', ...(extraHeaders || {}) };
  if (contentType) headers['Content-Type'] = contentType;
  const r = await fetch(withTok(url), { method, headers, body });
  const text = await r.text();
  if (!r.ok) {
    let msg = text;
    try {
      const j = JSON.parse(text);
      msg = (j && (j.message || j.error)) || text;
    } catch {
      /* plain text */
    }
    throw new Error(msg || `HTTP ${r.status}`);
  }
  return text;
}

// The console server refuses an encoded slash (%2F) anywhere in the request URI (Grizzly: 404, Jetty: 400), before
// any handler runs — so a query-param value that is a hierarchical path (e.g. api/restful-api-dev.xml)
// must carry a real '/', not %2F. A literal slash is legal in a query string; encode everything else.
const encPath = (p: string) => encodeURIComponent(p).replace(/%2F/gi, '/');
const tcf = (p: string) => 'testcaseFileName=' + encPath(p);
export const ISSUE_TRACKER_FILE = 'gatf-issuetracking-api-int.xml';

// ---- execution (Slice D1) ----
// Both success (200) and the "in progress"/failure (400) responses carry a JSON body we need, so
// execFetch never throws on status — it returns { ok, data }. `error` is a status string, or an
// array [lineText, line, relFile, msg] (+ `others`) when the run failed with a parse/runtime error.
// Live load/distributed reporting (delta-064): while a load run is in progress the /execute GET poll
// carries per-run samples the classic UI graphed live. Server format (RuntimeReportUtil.getEntry):
//   lstats[i] = [prefix, runNo, reportUrl, node, epochMs, [total,failed,skipped,execMs], selStats|null, fname|null]
//   sstats[i] = "node|runNo|1|0"  (pipe: node, run, pass-flag, …)   gstats = rolling TestSuiteStats
export type LoadStatEntry = [
  string, // 0 prefix ("Run"/"L")
  string, // 1 runNo
  string | null, // 2 report file (→ /reports/<file>)
  string | null, // 3 node
  number, // 4 epoch ms
  number[], // 5 [total, failed, skipped, execMs]
  unknown, // 6 selenium sub-stats (usually null for API load)
  string | null, // 7 optional label
];
export interface LiveGStats {
  totalSuiteRuns?: number;
  totalTestCount?: number;
  failedTestCount?: number;
  skippedTestCount?: number;
  executionTime?: number;
  actualExecutionTime?: number;
  [k: string]: unknown;
}
export interface ExecStatus {
  error: string | (string | number | null)[];
  is_paused?: boolean;
  others?: (string | number | null)[][];
  loadTestingEnabled?: boolean;
  lstats?: LoadStatEntry[];
  sstats?: string[];
  gstats?: LiveGStats;
  [k: string]: unknown;
}
async function execFetch(
  method: string,
  pluginType: string,
  files?: string[],
  query = '',
): Promise<{ ok: boolean; data: ExecStatus }> {
  const r = await fetch(withTok('/execute?pluginType=' + encodeURIComponent(pluginType) + query), {
    method,
    headers: files ? { 'Content-Type': 'application/json', Accept: 'application/json' } : { Accept: 'application/json' },
    body: files ? JSON.stringify(files) : undefined,
  });
  const text = await r.text();
  let data: ExecStatus;
  try {
    data = JSON.parse(text) as ExecStatus;
  } catch {
    data = { error: text || `HTTP ${r.status}` };
  }
  return { ok: r.ok, data };
}

// ---- single-test run + pause-on-element (Slice D2b) ----
// PUT /reports?action=playTest&testcaseFileName&testCaseName runs one test; poll pausedLineNo for the
// live line + pause state; pauseElSearch/unPauseElSearch toggle the pause, restartSubtest / stop control it.
export interface RunPaused {
  is_paused?: boolean;
  line?: number; // 1-based; -1 when not at a line
  file?: string;
  running?: boolean;
  error?: string | unknown[];
  m?: string;
  [k: string]: unknown;
}
async function runPut(action: string, extra = ''): Promise<RunPaused> {
  const r = await fetch(withTok('/reports?action=' + action + extra), {
    method: 'PUT',
    headers: { Accept: 'application/json' },
  });
  const text = await r.text();
  try {
    const j = JSON.parse(text) as RunPaused;
    return typeof j === 'object' && j ? j : { m: String(text) };
  } catch {
    return { m: text || `HTTP ${r.status}` };
  }
}

// ---- online debugger (Slice D2) ----
// -5 suspend; -6 terminate; -7 heartbeat {s,r,p,n,v,t}; b<n>/r<n> add/remove breakpoint (server uses n+1).
// Debug protocol line codes for PUT /reports?action=debug (GatfReportsHandler dispatch). Breakpoint
// codes carry the 0-based gutter index — the server adds 1 — so pass the 1-based line here.
export const DBG = {
  INIT: '0',
  STEP_INTO: '-1',
  STEP_OUT: '-2',
  STEP_OVER: '-3',
  CONTINUE: '-4',
  SUSPEND: '-5',
  TERMINATE: '-6',
  HEARTBEAT: '-7',
  RESTART_SUBTEST: '-8', // Δ163n (bug 5): restart the subtest the debuggee is paused in
  addBreakpoint: (line1: number) => 'b' + (line1 - 1),
  removeBreakpoint: (line1: number) => 'r' + (line1 - 1),
} as const;

export interface DbgResponse {
  s?: boolean; // command accepted / session ok
  c?: string; // source code (init)
  l?: unknown; // debuggable lines map (init)
  i?: number; // initial current line (init, 1-based)
  p?: number; // prevLine (current paused line)
  n?: number; // nextLine
  r?: boolean; // running (heartbeat)
  v?: number; // debugger state (heartbeat = last action code)
  t?: string; // current file (heartbeat)
  z?: string; // Δ163o: the ended session's kept trace.zip URL (retain-on-failure / on)
  o?: boolean; // Δ163o: the debuggee has really paused at least once (false while it is still starting)
  q?: boolean; // 6.0: the debuggee is stopped now (false while it runs after Continue / Step / Restart)
  m?: string; // error message
  [k: string]: unknown;
}
async function dbgFetch(
  lineCode: string,
  tcf: string,
  tc: string,
  sessionId: string,
  sline?: string,
): Promise<DbgResponse> {
  let url =
    '/reports?action=debug&line=' +
    encodeURIComponent(lineCode) +
    '&testcaseFileName=' +
    encPath(tcf) +
    '&testCaseName=' +
    encodeURIComponent(tc) +
    '&sessionId=' +
    encodeURIComponent(sessionId);
  if (sline != null) url += '&sline=' + encodeURIComponent(sline);
  const r = await fetch(withTok(url), { method: 'PUT', headers: { Accept: 'application/json' } });
  const text = await r.text();
  // note: the handler also returns plain-text "Fail: …" for bad command/session
  try {
    const j = JSON.parse(text) as DbgResponse;
    return typeof j === 'object' && j ? j : { s: false, m: String(text) };
  } catch {
    return { s: false, m: text || `HTTP ${r.status}` };
  }
}

// Flatten the debuggableLines map (l) for a file into a set of 1-based line numbers.
export function debugLinesFor(l: unknown, file: string): Set<number> {
  const out = new Set<number>();
  const root = l && typeof l === 'object' ? (l as Record<string, unknown>)[file] : undefined;
  const walk = (x: unknown) => {
    if (Array.isArray(x)) {
      if (typeof x[0] === 'number') out.add(x[0]);
      x.forEach(walk);
    }
  };
  walk(root);
  return out;
}

// ---- test importers (Phase 11 Playwright/JMeter, Q2 cURL/Postman/HAR) — POST source to /import, preview or save ----
export type ImportType = 'playwright' | 'jmeter' | 'curl' | 'postman' | 'har' | 'openapi' | 'flow';
export interface ImportUnsupported {
  line: number;
  construct: string;
  reason: string;
  location?: string; // Δ189: "line 12", "item[0].item[2]", "entries[5]", "Test Plan › Users › Login"
  impact?: 'info' | 'partial' | 'skipped'; // Δ189: what it did to its request/statement
}
/** Δ189: requests (statements for Playwright) and how many came over whole, with a gap, or not at all. */
export interface ImportFidelity {
  unit: string;
  requests: number;
  converted: number;
  partial: number;
  skipped: number;
  warnings: number;
}
export interface ImportResultDto {
  type: string;
  fileName: string;
  kind: 'sel' | 'xml';
  content: string;
  unsupported: ImportUnsupported[];
  stats: Record<string, number | string | Record<string, number>>;
  loadConfig?: Record<string, number | boolean>; // JMeter: first ThreadGroup as gatf-config load keys
  variables?: Record<string, string>; // Postman collection variables / OpenAPI auth placeholders for gatf-config globalVariables
  drift?: { added: string[]; removed: string[]; changed: string[] }; // OpenAPI re-import vs the existing .xml
  spec?: string; // OpenAPI: spec file the cases' contract pointers reference (saved beside the .xml)
  sideFiles?: string[]; // M17 flow: files saved beside the .xml (the vegeta targets)
  fidelity?: ImportFidelity; // Δ189
  saved?: boolean;
  savedPath?: string;
  validation?: string;
  error?: string;
}
/** OpenAPI multi-file upload: the other files, by path relative to the main spec (for its relative-file $refs). */
export interface ImportBundle {
  mainName?: string;
  files: Record<string, string>;
}
// M17: a run's network.har → a saved load test of the same flow (POST /import?type=flow&save=true)
export interface FlowLoadOptions {
  users?: number;
  durationSeconds?: number;
  rate?: number;
  engine?: string;
}
async function flowToLoadReq(har: string, fileName: string, o: FlowLoadOptions = {}): Promise<ImportResultDto> {
  const qs =
    '/import?type=flow&save=true&fileName=' +
    encodeURIComponent(fileName) +
    (o.users ? '&users=' + o.users : '') +
    (o.durationSeconds ? '&duration=' + o.durationSeconds : '') +
    (o.rate ? '&rate=' + o.rate : '') +
    (o.engine ? '&engine=' + encodeURIComponent(o.engine) : '');
  const r = await fetch(withTok(qs), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: har,
  });
  const d = (await r.json().catch(() => ({ error: 'HTTP ' + r.status }))) as ImportResultDto;
  if (!r.ok || d.error) throw new Error(d.error || 'HTTP ' + r.status);
  return d;
}

/** M17: the load-test file name for a trace's script: `tests/ui/login.sel` → `login-load.xml`. */
export function flowLoadFileName(selFile: string | null | undefined, runId: string): string {
  const base = (selFile || runId || 'flow').replace(/\\/g, '/').split('/').pop()!.replace(/\.[A-Za-z0-9]+$/, '');
  const safe = base.replace(/[^A-Za-z0-9_.-]+/g, '_') || 'flow';
  return (safe.endsWith('-load') ? safe : safe + '-load') + '.xml';
}

async function importSourceReq(
  type: ImportType,
  fileName: string,
  save: boolean,
  source: string,
  filter?: string,
  negative?: boolean,
  bundle?: ImportBundle,
): Promise<ImportResultDto> {
  const multi = !!bundle && Object.keys(bundle.files).length > 0;
  const qs =
    '/import?type=' +
    encodeURIComponent(type) +
    (fileName ? '&fileName=' + encodeURIComponent(fileName) : '') +
    (save ? '&save=true' : '') +
    (filter ? '&filter=' + encodeURIComponent(filter) : '') +
    (negative ? '&negative=true' : '') +
    (multi ? '&bundle=true' : '');
  const r = await fetch(withTok(qs), {
    method: 'POST',
    headers: { 'Content-Type': multi ? 'application/json' : 'text/plain; charset=utf-8', Accept: 'application/json' },
    body: multi ? JSON.stringify({ main: source, mainName: bundle!.mainName, files: bundle!.files }) : source,
  });
  const d = (await r.json().catch(() => ({}))) as ImportResultDto;
  if (!r.ok) return { ...d, error: d?.error || 'HTTP ' + r.status } as ImportResultDto;
  return d;
}

// ---- record mode (Phase 11) — drive a live browser recording, poll steps, stop/save ----
export interface RecordStart {
  sessionId?: string;
  running?: boolean;
  error?: string;
}
export interface RecordSteps {
  running: boolean;
  lines: string[];
  count: number;
  error?: string;
}
export interface RecordStop {
  content?: string;
  lines?: string[];
  count?: number;
  error?: string;
}
export interface RecordSave {
  saved?: boolean;
  savedPath?: string;
  validation?: string;
  error?: string;
}
// Δ148 pick locator: server-side ranking (LocatorRanking) and the live-browser picker of a recording session
export interface RecordPick extends RankReply {
  seq: number;
  cancelled: boolean;
}
export interface RecordPicked {
  running: boolean;
  armed: boolean;
  pick: RecordPick | null;
  error?: string;
}
async function rankLocator(raw: Pick<PickRaw, 'cand' | 'sel'>): Promise<RankReply> {
  const r = await fetch(withTok('/record?action=rank'), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify({ cand: raw.cand, sel: raw.sel }),
  });
  const d = (await r.json().catch(() => ({}))) as RankReply;
  if (!r.ok) return { ...d, error: d?.error || 'HTTP ' + r.status } as RankReply;
  return d;
}

async function recordPost<T>(qs: string): Promise<T> {
  const r = await fetch(withTok(qs), { method: 'POST', headers: { Accept: 'application/json' } });
  const d = (await r.json().catch(() => ({}))) as T & { error?: string };
  if (!r.ok && !d.error) (d as { error?: string }).error = 'HTTP ' + r.status;
  return d as T;
}

// H1 (Δ150): heal + accept on /record. JSON bodies (paths never go in the query); the reply body always comes back
// with its HTTP status, so 409 conflict / 422 invalid / 400 bad input are results to show, not throws.
async function healReq<T>(action: 'heal' | 'healApply', body: unknown): Promise<T & { error?: string; httpStatus: number }> {
  const r = await fetch(withTok('/record?action=' + action), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify(body),
  });
  const d = (await r.json().catch(() => ({}))) as T & { error?: string; status?: unknown };
  if (!r.ok && !d.error && d.status === undefined) (d as { error?: string }).error = 'HTTP ' + r.status;
  return { ...d, httpStatus: r.status };
}

// ---- SPA crawler (G3) — start a browser-driven crawl, poll progress, fetch result, save ----
export interface CrawlStartBody {
  seed: string;
  maxPages?: number;
  maxDepth?: number;
  loginUrl?: string;
  username?: string;
  password?: string;
  userSel?: string;
  passSel?: string;
  submitSel?: string;
  submitForms?: boolean;
  exclude?: string;
  headless?: boolean;
  browser?: 'chrome' | 'firefox' | 'edge';
  suiteName?: string;
}
export interface CrawlPage {
  url: string;
  title?: string;
  depth: number;
  forms: number;
  fields: number;
  buttons: number;
  error?: string;
}
export interface CrawlStatus {
  running: boolean;
  done: boolean;
  visited: number;
  maxPages: number;
  queued: number;
  current?: string | null;
  elapsedMs: number;
  pages: CrawlPage[];
  log: string[];
  loginWarning?: string;
  error?: string;
}
export interface CoverageItem {
  url: string;
  title?: string;
  depth: number;
  forms: number;
  fields: number;
  required: number;
  buttons: number;
  links: number;
  score: number;
  priority: 'high' | 'medium' | 'low' | 'error';
  reasons: string;
}
export interface CrawlResult {
  content?: string;
  coverage?: CoverageItem[];
  error?: string;
}
export interface CrawlSave {
  savedPath?: string;
  coveragePath?: string;
  validation?: string;
  error?: string;
}
async function crawlCall<T>(qs: string, method: 'GET' | 'POST', body?: unknown): Promise<T> {
  const r = await fetch(withTok(qs), {
    method,
    headers: body ? { 'Content-Type': 'application/json', Accept: 'application/json' } : { Accept: 'application/json' },
    body: body ? JSON.stringify(body) : undefined,
  });
  const d = (await r.json().catch(() => ({}))) as T & { error?: string };
  if (!r.ok && !d.error) (d as { error?: string }).error = 'HTTP ' + r.status;
  return d as T;
}

export const api = {
  reports: () => getJson<ReportsIndex>('/api/reports'),
  configs: () => getJson<ConfigsIndex>('/api/configs'),
  config: () => getJson<ConfigResponse>('/api/config'),
  testfiles: () => getJson<TestFilesIndex>('/api/testfiles'),
  testfile: (path: string) => getJson<TestFileContent>('/api/testfile?path=' + encodeURIComponent(path)),
  reportData: (url: string) => getJson<ReportData>(url),
  // M12: a run's gatf-results.json (CLI runs write it to the out dir root; merge-reports to the merged dir)
  runResults: (url: string) => getJson<import('./report/results').RunResults>(url),
  // M13: every plugin a script can call (built-ins, plugins.txt, plugins/*.jar) with docs, for completion
  plugins: () => getJson<PluginInfo[]>('/api/plugins'),
  // M10: one `a11y check` result file (attachment)
  a11yResult: (url: string) => getJson<A11yResult>(url),
  // M12: archived runs for the trend chart, newest first
  history: (limit = 10) => getJson<import('./report/history').HistoryIndex>('/api/history?limit=' + limit),
  // ---- config editor (Slice B) — authoritative round-trip via the legacy /configure handler ----
  misc: () => getJson<Record<string, unknown>>('/misc'),
  // ---- auth (Slice E) ----
  probeAuth: () => probeAuth(),
  login: (username: string, password: string) => loginReq(username, password),
  logout: () => sessionStorage.removeItem('token'),
  // ---- data source statistics (Slice E) ----
  dsStats: () => getJson<Record<string, string[][]>>('/profile?dsnames=all'),
  configExecutor: () => getJson<Record<string, unknown>>('/configure?configType=executor'),
  saveConfigExecutor: (cfg: Record<string, unknown>) =>
    postJson<Record<string, unknown>>('/configure?configType=executor', cfg),
  // generic config by type (executor | generator | …)
  configByType: (configType: string) =>
    getJson<Record<string, unknown>>('/configure?configType=' + encodeURIComponent(configType)),
  saveConfig: (configType: string, cfg: Record<string, unknown>) =>
    postJson<Record<string, unknown>>('/configure?configType=' + encodeURIComponent(configType), cfg),
  // ---- test files (Slice C) ----
  testcaseFiles: async (): Promise<TestcaseFileEntry[]> => {
    const raw = await getJson<[string, string | null][]>('/testcasefiles');
    return (raw || []).map(([path, attr]) => ({ path, attr: attr || '' }));
  },
  readSel: (path: string) => getText('/testcases?' + tcf(path)),
  // declared subtests in a .sel file (for @call autocomplete)
  subtests: (path: string) => getJson<string[]>('/testcasefiles?' + tcf(path) + '&allsubtests=true'),
  // cross-file navigation (C2.1): resolve an include/import/config/dynprops target → [targetFile]
  resolveRef: (path: string, ref: string) =>
    getJson<string[]>('/testcasefiles?' + tcf(path) + '&referencedFile=' + encPath(ref)),
  // resolve an @call subtest reference → [targetFile, lineNo]
  resolveSubtest: (path: string, call: string) =>
    getJson<[string, number]>('/testcasefiles?' + tcf(path) + '&possibleSubtestFuncCall=' + encodeURIComponent(call)),
  readXmlCases: (path: string, configType?: string) =>
    getJson<ApiTestCase[]>('/testcases?' + tcf(path) + (configType ? '&configType=' + encodeURIComponent(configType) : '')),
  // Save raw .sel content; the server writes it and parse-validates — returns parse errors on failure.
  saveSel: async (path: string, text: string): Promise<SaveSelResult> => {
    const r = await fetch(withTok('/testcases?' + tcf(path)), {
      method: 'POST',
      headers: { 'Content-Type': 'text/plain; charset=utf-8' },
      body: text,
    });
    if (r.ok) return { ok: true };
    const body = await r.text();
    try {
      const j = JSON.parse(body) as { error?: SelParseError; others?: SelParseError[] };
      const errors: SelParseError[] = [];
      if (j.error) errors.push(j.error);
      if (Array.isArray(j.others)) errors.push(...j.others);
      return errors.length ? { ok: false, errors } : { ok: false, errors: [], message: body };
    } catch {
      return { ok: false, errors: [], message: body || `HTTP ${r.status}` };
    }
  },
  createTestcaseFile: (path: string) => sendReq('POST', '/testcasefiles?' + tcf(path)),
  renameTestcaseFile: (from: string, to: string) =>
    sendReq('PUT', '/testcasefiles?' + tcf(from) + '&testcaseFileNameTo=' + encPath(to)),
  deleteTestcaseFile: (path: string) => sendReq('DELETE', '/testcasefiles?' + tcf(path)),
  // Δ163n (bug 8): upload one test file, or a .zip unpacked into its folder; raw body (no multipart)
  uploadTestFile: async (path: string, body: Blob, overwrite = false): Promise<{ written: string[]; skipped: string[] }> => {
    const text = await sendReq(
      'POST',
      '/testcasefiles?' + tcf(path) + '&upload=true' + (overwrite ? '&overwrite=true' : ''),
      body,
      'application/octet-stream',
    );
    const j = JSON.parse(text) as { written?: string[]; skipped?: string[] };
    return { written: j.written ?? [], skipped: j.skipped ?? [] };
  },
  // structured .xml API test-case CRUD (TestCase JSON; server validates)
  addCase: (path: string, tc: ApiTestCase, configType?: string) =>
    sendReq(
      'POST',
      '/testcases?' + tcf(path) + (configType ? '&configType=' + encodeURIComponent(configType) : ''),
      JSON.stringify(tc),
      'application/json',
    ),
  updateCase: (path: string, origName: string, tc: ApiTestCase, configType?: string) =>
    sendReq(
      'PUT',
      '/testcases?' +
        tcf(path) +
        '&tcName=' +
        encodeURIComponent(origName) +
        (configType ? '&configType=' + encodeURIComponent(configType) : ''),
      JSON.stringify(tc),
      'application/json',
    ),
  deleteCase: (path: string, name: string, configType?: string) =>
    sendReq(
      'DELETE',
      '/testcases?' + tcf(path) + (configType ? '&configType=' + encodeURIComponent(configType) : ''),
      undefined,
      undefined,
      { testcasename: name },
    ),
  // ---- execution (Slice D1) — async start-then-poll over /execute ----
  // query: the Execute view's grep / tag filter (execFilterQuery), '' = run everything in the selected files
  execStart: (pluginType: string, files: string[], query = '') => execFetch('PUT', pluginType, files, query),
  execPoll: (pluginType: string) => execFetch('GET', pluginType),
  execStop: (pluginType: string) => execFetch('DELETE', pluginType),
  // ---- API test Play / Replay (delta-064) ----
  // Play  = run the test AS DEFINED in its file (no body; ignores the captured request).
  // Replay= re-run the CAPTURED request from the failed TestCaseReport (actual URL / body / headers as sent).
  // Both return the fresh TestCaseReport (status / response / headers refreshed).
  playApiTest: async (fileName: string, testCaseName: string): Promise<TestCaseReport> => {
    const t = await sendReq(
      'PUT',
      '/reports?action=playTest&' + tcf(fileName) + '&testCaseName=' + encodeURIComponent(testCaseName),
    );
    return JSON.parse(t) as TestCaseReport;
  },
  replayApiTest: async (
    fileName: string,
    testCaseName: string,
    report: TestCaseReport,
  ): Promise<TestCaseReport> => {
    const t = await sendReq(
      'PUT',
      '/reports?action=replayTest&' + tcf(fileName) + '&testCaseName=' + encodeURIComponent(testCaseName),
      JSON.stringify(report),
      'application/json',
    );
    return JSON.parse(t) as TestCaseReport;
  },
  // ---- test-case documents: GET /misc?action=testdocs&format=xlsx|csv → gatf-testcases.xlsx | gatf-testdocs-csv.zip ----
  downloadTestDocs: async (format: 'xlsx' | 'csv' = 'xlsx'): Promise<string> => {
    const r = await fetch(withTok('/misc?action=testdocs&format=' + format));
    if (!r.ok) throw new Error((await r.text()) || `HTTP ${r.status}`);
    const m = /filename="([^"]+)"/.exec(r.headers.get('Content-Disposition') || '');
    const name = m ? m[1] : format === 'csv' ? 'gatf-testdocs-csv.zip' : 'gatf-testcases.xlsx';
    const href = URL.createObjectURL(await r.blob());
    const a = document.createElement('a');
    a.href = href;
    a.download = name;
    a.click();
    setTimeout(() => URL.revokeObjectURL(href), 0);
    return name;
  },
  // ---- raise a defect (classic report viewer): the issue-tracker APIs in gatf-issuetracking-api-int.xml ----
  issueApis: async (): Promise<string[]> =>
    (await api.readXmlCases(ISSUE_TRACKER_FILE, 'issuetrackerapi'))
      .map((c) => String(c.name || ''))
      .filter((n) => n && n !== 'authapi'),
  // getContent renders the issue API's url/body templates ($report = the failed report); createIssue sends them.
  // An issue API without a body template is executed by getContent itself (its report then carries a status).
  raiseDefect: async (issueApi: string, failed: TestCaseReport): Promise<TestCaseReport> => {
    const u = (action: string) =>
      '/reports?action=' + action + '&isExternalLogsApi=true&' + tcf(ISSUE_TRACKER_FILE) + '&testCaseName=' + encodeURIComponent(issueApi);
    const c = JSON.parse(await sendReq('PUT', u('getContent'), JSON.stringify(failed), 'application/json')) as TestCaseReport;
    if (c.status) return c;
    const t = await sendReq('PUT', u('createIssue'), JSON.stringify({ url: c.url, requestContent: c.requestContent }), 'application/json');
    return JSON.parse(t) as TestCaseReport;
  },
  // ---- online debugger (Slice D2) — /reports?action=debug protocol ----
  dbg: (lineCode: string, tcf: string, tc: string, sessionId: string, sline?: string) =>
    dbgFetch(lineCode, tcf, tc, sessionId, sline),
  // Server-push channel (delta-040): SSE stream of {s,r,p,n,v,t}. Consumed via EventSource; replaces the
  // ~900ms heartbeat poll. Commands still go over dbg() (PUT). Token is appended like every other call.
  debugStreamUrl: (sessionId: string) =>
    withTok('/reports?action=debugStream&sessionId=' + encodeURIComponent(sessionId)),
  // WebSocket push channel (delta-041): ws(s)://<host>/gatfjdb. The client sends the sessionId as its first
  // message; the server pushes the same {s,r,p,n,v,t} frames. Preferred over SSE, which stays as fallback.
  debugWsUrl: () =>
    withTokenParam((location.protocol === 'https:' ? 'wss:' : 'ws:') + '//' + location.host + '/gatfjdb', authToken()),
  // ---- single-test run + pause-on-element (Slice D2b) ----
  playTest: (tcf: string, tc: string) =>
    runPut(
      'playTest',
      '&testcaseFileName=' + encPath(tcf) + '&testCaseName=' + encodeURIComponent(tc),
    ),
  pausedLine: () => runPut('pausedLineNo'),
  // M15: the newest live screencast frame of a running script (GET /api/live), or null when nothing newer
  liveFrame: (file: string, after: number) => liveFrameReq(file, after),
  pauseEl: (pause: boolean) => runPut(pause ? 'pauseElSearch' : 'unPauseElSearch'),
  restartSubtest: () => runPut('restartSubtest'),
  stopRun: () => runPut('stop'),
  // ---- test importers (Phase 11 / Q2) ----
  importSource: (
    type: ImportType,
    fileName: string,
    save: boolean,
    source: string,
    filter?: string,
    negative?: boolean,
    bundle?: ImportBundle,
  ) => importSourceReq(type, fileName, save, source, filter, negative, bundle),
  flowToLoad: (har: string, fileName: string, o?: FlowLoadOptions) => flowToLoadReq(har, fileName, o),
  // ---- SPA crawler (G3) ----
  crawlStart: (b: CrawlStartBody) => crawlCall<{ sessionId?: string; error?: string }>('/crawl?action=start', 'POST', b),
  crawlStatus: (id: string) => crawlCall<CrawlStatus>('/crawl?action=status&sessionId=' + encodeURIComponent(id), 'GET'),
  crawlStop: (id: string) => crawlCall<CrawlStatus>('/crawl?action=stop&sessionId=' + encodeURIComponent(id), 'POST'),
  crawlResult: (id: string) => crawlCall<CrawlResult>('/crawl?action=result&sessionId=' + encodeURIComponent(id), 'GET'),
  crawlSave: (id: string, fileName: string) =>
    crawlCall<CrawlSave>('/crawl?action=save&sessionId=' + encodeURIComponent(id) + '&fileName=' + encodeURIComponent(fileName), 'POST'),
  // ---- record mode (Phase 11) ----
  recordStart: (url: string, browser = 'chrome') =>
    recordPost<RecordStart>('/record?action=start&url=' + encodeURIComponent(url) + '&browser=' + encodeURIComponent(browser)),
  recordSteps: (sessionId: string) =>
    getJson<RecordSteps>('/record?action=steps&sessionId=' + encodeURIComponent(sessionId)),
  recordStop: (sessionId: string) =>
    recordPost<RecordStop>('/record?action=stop&sessionId=' + encodeURIComponent(sessionId)),
  recordSave: (sessionId: string, fileName: string) =>
    recordPost<RecordSave>(
      '/record?action=save&sessionId=' + encodeURIComponent(sessionId) + '&fileName=' + encodeURIComponent(fileName),
    ),
  // ---- Δ148 pick locator ----
  rankLocator,
  recordTestId: () => getJson<{ testIdAttribute: string }>('/record?action=tid'),
  recordList: () => getJson<{ sessions: Array<{ sessionId: string; browser: string }> }>('/record?action=list'),
  recordPick: (sessionId: string, on: boolean) =>
    recordPost<{ armed?: boolean; error?: string }>('/record?action=pick&sessionId=' + encodeURIComponent(sessionId) + '&on=' + on),
  recordPicked: (sessionId: string) => getJson<RecordPicked>('/record?action=picked&sessionId=' + encodeURIComponent(sessionId)),
  // ---- H1 healer (Δ150): proposals from a failed step's trace; Accept writes one of them after validateSel ----
  heal: (b: { trace?: string; file?: string; step?: string }) => healReq<import('./editor/heal').HealResult>('heal', b),
  healApply: (healId: string, rank: number) => healReq<import('./editor/heal').HealApplyResult>('healApply', { healId, rank }),
  // ---- H6 coverage index (Δ155): the payload is checked by report/coverageIndex.asCoverageIndex ----
  coverageIndex: (report: string, crawl?: string) =>
    getJson<unknown>('/api/coverage?report=' + encodeURIComponent(report) + (crawl ? '&crawl=' + encodeURIComponent(crawl) : '')),
  // ---- Δ197 schedules + triggers ----
  schedules: () => getJson<import('./schedule/schedules').SchedulesIndex>('/schedules'),
  scheduleHistory: (limit = 50, id?: string) =>
    getJson<import('./schedule/schedules').ScheduleHistory>(
      '/schedules/history?limit=' + limit + (id ? '&id=' + encodeURIComponent(id) : ''),
    ),
  scheduleRun,
  // ---- Δ190 traceability: GET /misc?action=testdocs&format=json → gatf-traceability.json (schema gatf-traceability/1) ----
  traceability: () => getJson<TraceabilityModel>('/misc?action=testdocs&format=json'),
  // ---- Δ201 data-source panel: list (no passwords), test connection, read-only query console ----
  dataSources: () => getJson<DataSourcesIndex>('/datasources'),
  dataSourceTest: (name: string) => dsCall<DataSourceTestResult>('/datasources/test', { name }),
  dataSourceQuery: (req: DataSourceQueryRequest) => dsCall<DataSourceQueryResult>('/datasources/query', req),
  // ---- Δ235 Re-run failed: GET /api/last-failed previews the out folder's failed tests; PUT /execute?lastFailed= runs them ----
  lastFailed: (mode: LastFailedMode = 'failed') => getJson<LastFailedPreview>('/api/last-failed?mode=' + mode),
  rerunFailed: (pluginType: string, mode: LastFailedMode = 'failed', query = '') =>
    execFetch('PUT', pluginType, [], '&lastFailed=' + mode + query),
};

// Δ188: adopt a ?token= from the console URL before the first call (see urlToken.ts).
adoptUrlTokenFromLocation();
// ---- Δ167 OpenAPI drift: GET /api/drift; errors carry the server's message (and the run's contract specs) ----
export class DriftRequestError extends Error {
  constructor(
    message: string,
    public specs: string[] = [],
  ) {
    super(message);
  }
}
export async function fetchOpenapiDrift(report: string, spec?: string, base?: string): Promise<unknown> {
  const url =
    '/api/drift?report=' +
    encodeURIComponent(report) +
    (spec ? '&spec=' + encodeURIComponent(spec) : '') +
    (base ? '&base=' + encodeURIComponent(base) : '');
  const r = await fetch(withTok(url), { headers: { Accept: 'application/json' } });
  const body: unknown = await r.json().catch(() => null);
  if (!r.ok) {
    const b = (body ?? {}) as { error?: unknown; specs?: unknown };
    const specs = Array.isArray(b.specs) ? b.specs.filter((s): s is string => typeof s === 'string') : [];
    throw new DriftRequestError(typeof b.error === 'string' ? b.error : `HTTP ${r.status}`, specs);
  }
  return body;
}
// ---- Δ169: SLO verdict, the `slo` section of api-index / load-report / load-distributed sidecars ----
export interface SloOutcome {
  threshold: string;
  scope?: string | null;
  metric: string;
  op: string;
  limit: number;
  limitText: string;
  status: 'PASS' | 'FAIL' | 'UNKNOWN' | 'NO_DATA';
  actual?: number | null;
  actualText: string;
  endpoint?: string | null;
  samples: number;
  detail?: string | null;
  breach: boolean;
}
export interface SloVerdict {
  type: 'slo';
  passed: boolean;
  samples: number;
  abortedBy?: string | null;
  onMissing: 'fail' | 'ignore';
  breaches: SloOutcome[];
  thresholds: SloOutcome[];
}
/** The `slo` section of a report sidecar, or null when the run had none or it is malformed. */
export function sloOf(data: unknown): SloVerdict | null {
  const s = (data as { slo?: unknown } | null)?.slo as SloVerdict | undefined;
  return s && s.type === 'slo' && Array.isArray(s.thresholds) && Array.isArray(s.breaches) ? s : null;
}
// Δ197: POST /schedules/run answers 202 (queued) or 409 (skipped: overlap or disabled), both with { run }.
async function scheduleRun(id: string): Promise<{ run?: import('./schedule/schedules').ScheduleRun; error?: string }> {
  const r = await fetch(withTok('/schedules/run?id=' + encodeURIComponent(id)), {
    method: 'POST',
    headers: { Accept: 'application/json' },
  });
  const d = (await r.json().catch(() => ({}))) as { run?: import('./schedule/schedules').ScheduleRun; error?: string };
  if (!r.ok && r.status !== 409 && !d.error) d.error = 'HTTP ' + r.status;
  return d;
}

// ---- Δ190 traceability model (com.gatf.docs.TraceView.json) ----
export interface TraceabilityModel {
  schema: string;
  statusApplied: boolean;
  summary: { requirements: number; covered: number; coveragePct: number; passing: number; failing: number; testCases: number; unlinked: number };
  testCases: Array<{
    id: string;
    title: string;
    type: string;
    module: string;
    source: string;
    priority: string;
    status: string;
    requirements: string[];
    tags: string[];
    variants?: Record<string, string>;
  }>;
  requirements: Array<{ id: string; title: string; module: string; tests: string[]; passed: number; failed: number; notRun: number; status: string; note: string }>;
  unlinked: string[];
  variants: string[];
}

// Δ185: one database assertion's outcome (TestCaseReport.dbChecks); every text is masked server-side.
export interface DbCheck {
  name?: string;
  dataSource: string;
  collection?: string;
  query?: string;
  binds?: Record<string, string>;
  expected?: string[];
  passed?: boolean;
  skipped?: boolean;
  message?: string;
  mismatches?: string[];
  rowCount?: number;
  columns?: string[];
  rows?: Array<Record<string, string | null>>;
  durationMs?: number;
  queryMs?: number;
  attempts?: number;
  withinMs?: number;
}

// ---- Δ201 data-source panel (GET /datasources, POST /datasources/test, POST /datasources/query) ----
export interface DataSourceInfo {
  name: string;
  kind: 'jdbc' | 'mongo' | 'cassandra' | 'redis' | 'valkey' | 'elasticsearch' | 'opensearch' | 'clickhouse' | 'dynamodb' | 'neo4j' | 'custom';
  class?: string;
  url?: string | null;
  driver?: string | null;
  user?: string | null;
  hasPassword?: boolean | null;
  poolSize?: number;
  allowWrites: boolean;
}
export interface DataSourcesIndex {
  profile?: string | null;
  protected?: boolean;
  dataSources: DataSourceInfo[];
}
export interface DataSourceTestResult {
  name?: string;
  ok?: boolean;
  message?: string;
  durationMs?: number;
  error?: string;
}
export interface DataSourceQueryRequest {
  name: string;
  query: string;
  collection?: string;
  maxRows?: number;
  timeoutSec?: number;
}
export interface DataSourceQueryResult {
  columns?: string[];
  rows?: Array<Record<string, unknown>>;
  truncated?: boolean;
  maxRows?: number;
  durationMs?: number;
  error?: string;
  refused?: boolean;
}
// A 400 (a refused statement) still carries the server's JSON, so the console can show why.
async function dsCall<T>(url: string, body: unknown): Promise<T> {
  const r = await fetch(withTok(url), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify(body),
  });
  const d = (await r.json().catch(() => ({}))) as T & { error?: string };
  if (!r.ok && !d.error) (d as { error?: string }).error = 'HTTP ' + r.status;
  return d as T;
}

// ---- Δ195 live load view: GET /loadlive (SSE from the Δ170 metric stream) ----
/** One result map of a load case's final frame; every number is the PerfSummary key as reported (absent = not reported). */
export interface LiveLoadResult {
  result: number;
  tool?: string;
  requests?: number;
  rps?: number;
  avgMs?: number;
  p50Ms?: number;
  p90Ms?: number;
  p99Ms?: number;
  maxMs?: number;
  transportErrors?: number;
  httpErrors?: number;
}
/** One snapshot of one load case: `running` samples while the engine runs, one `final` when it ends. */
export interface LiveLoadFrame {
  seq: number;
  t: number;
  phase: 'running' | 'final';
  final: boolean;
  run?: string;
  scenario?: string;
  endpoint?: string;
  target?: string;
  tool?: string;
  startMs: number;
  running: boolean;
  users: number;
  elapsedS: number;
  targetRps?: number;
  results: LiveLoadResult[];
}
/** A Δ169 SLO threshold; `limit` is in ms (latency), a fraction (rate), a count or requests/s. */
export interface LiveThreshold {
  text: string;
  scope?: string;
  metric: string;
  kind: 'latency' | 'rate' | 'count' | 'throughput';
  op: '<' | '<=' | '>' | '>=';
  limit: number;
  limitText: string;
}
/** The stream's first event (and the snapshot body, plus `frames`). */
export interface LiveLoadHello {
  thresholds: LiveThreshold[];
  error?: string;
  seq: number;
  frames?: LiveLoadFrame[];
}
/** Δ195: the live load feed URL (EventSource sends no headers, so the token rides in the query like debugStreamUrl). */
export function loadLiveUrl(): string {
  return withTok('/loadlive');
}

/** Δ235: what Re-run failed would run (`gatf test --last-failed`), from the out folder's gatf-results.json. */
export type LastFailedMode = 'failed' | 'warned';
export interface LastFailedPreview {
  source: string;
  mode?: LastFailedMode;
  count: number;
  tests?: string[];
  scripts?: string[];
  apiFiles?: string[];
  pluginType?: string | null;
  error?: string;
}

// ---- Δ243b: file text guard + the Δ243a run contract (DELTA-243a table) ----
/** A reply that is not a file's own text: an HTML page or a script bundle (a wrong URL, or a fallback served for a 404). */
export class NotFileTextError extends Error {
  constructor(path: string, what: string) {
    super(`The server did not return the text of ${path} (got ${what}); nothing was loaded into the editor.`);
    this.name = 'NotFileTextError';
  }
}
const HTML_SNIFF_EXT = /\.(sel|props)$/i; // files that can never be an HTML page
const NOT_TEXT_TYPE = /html|javascript|ecmascript|image\/|octet-stream/i;
/** GET a test file's raw text. /testcases answers text/plain, so an HTML or JavaScript reply is refused, never shown. */
export async function getFileText(url: string, path: string): Promise<string> {
  const r = await fetch(withTok(url), { headers: { Accept: 'text/plain, application/json' } });
  if (!r.ok) throw new Error(`HTTP ${r.status} for ${url}`);
  const ct = r.headers?.get?.('Content-Type') || '';
  if (NOT_TEXT_TYPE.test(ct)) throw new NotFileTextError(path, ct.split(';')[0].trim());
  const text = await r.text();
  if (HTML_SNIFF_EXT.test(path) && /^\uFEFF?\s*<(!doctype\s+html|html[\s>])/i.test(text)) throw new NotFileTextError(path, 'an HTML page');
  return text;
}

/** Δ243a: the playTest reply (.sel) names this run's own result page; reportIndex is the run's selenium index. */
export interface PlayTestReport {
  /** "/reports/<run dir>/<page>.html"; its sidecar is the same path with .data.json */
  report?: string;
  reportIndex?: string;
}
/** The report URLs of a playTest reply, or null when it has none (an older server, or a compile error before the run). */
export function playTestReport(d: unknown): { html: string; data: string; index?: string } | null {
  const o = (d && typeof d === 'object' ? d : {}) as Record<string, unknown>;
  const rep = reportPath(o.report);
  if (!rep) return null;
  const html = rep.replace(/\.data\.json$/i, '.html');
  const data = /\.data\.json$/i.test(rep) ? rep : rep.replace(/\.html?$/i, '') + '.data.json';
  return { html, data, index: reportPath(o.reportIndex) ?? undefined };
}
/** A same-origin report path under /reports/ (a leading "/" is added), or null. Backslashes, whitespace and control
 *  characters are refused: a browser reads "/\\host" or "/<tab>/host" as another origin, and the token rides along. */
function reportPath(v: unknown): string | null {
  if (typeof v !== 'string') return null;
  const t = v.trim();
  if (!t || /[\\\s\u0000-\u001f\u007f]/.test(t)) return null;
  const p = t.startsWith('/') ? t : '/' + t;
  return /^\/reports\/[^/]/.test(p) && !/(^|\/)\.\.(\/|$)/.test(p) ? p : null;
}

/** Δ243a: pausedLineNo also says which part of a .sel playTest is under way (absent when no run is known). */
export type RunPhase = 'steps' | 'report';

/** Δ243a: pausedLineNo.file (relative to the test dir, "/"); older servers send an absolute or a backslash path. */
export function normRunFile(f: unknown): string {
  return typeof f === 'string' ? f.trim().replace(/\\/g, '/').replace(/^\.\//, '') : '';
}
/** True when the paused/stepped file is the script itself: same relative path, or an absolute path ending in it.
 *  Case-insensitive (Windows paths), backslash and "/" alike. An empty file (older server) is the script. */
export function isSameRunFile(file: unknown, script: string): boolean {
  const raw = typeof file === 'string' ? file : '';
  const f = normRunFile(raw);
  const s = normRunFile(script).replace(/^\/+/, '');
  if (!f) return true;
  // case matters except for a Windows path (a backslash or a drive letter), as on the server's file system
  const win = /\\|^[a-z]:/i.test(raw);
  const eq = (a: string, b: string) => (win ? a.toLowerCase() === b.toLowerCase() : a === b);
  if (eq(f, s)) return true;
  // an absolute path (older servers): "/…" or a drive letter, matched by its tail; a relative one must match exactly
  // ("lib/Common.sel" is not "Common.sel")
  return /^(\/|[a-z]:\/)/i.test(f) && f.length > s.length && eq(f.slice(f.length - s.length - 1), '/' + s);
}

// Δ243b: appended overrides (api.ts is append-only): readSel goes through the file-text guard, and rankLocator also
// sends the element kind (Δ243a picks the verb from it).
async function rankLocatorKind(raw: Pick<PickRaw, 'cand' | 'sel' | 'kind'>): Promise<RankReply> {
  const r = await fetch(withTok('/record?action=rank'), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify(raw.kind ? { cand: raw.cand, sel: raw.sel, kind: raw.kind } : { cand: raw.cand, sel: raw.sel }),
  });
  const d = (await r.json().catch(() => ({}))) as RankReply;
  if (!r.ok) return { ...d, error: d?.error || 'HTTP ' + r.status } as RankReply;
  return d;
}
Object.assign(api, {
  readSel: (path: string) => getFileText('/testcases?' + tcf(path), path),
  rankLocator: rankLocatorKind,
});
