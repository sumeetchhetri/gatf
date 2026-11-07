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
// Δ163p (bug 9): the counts of a selenium run summary. The run data (testsMap: node -> runs[] -> script -> browser ->
// rows [name, href, status, error, time]) mixes three kinds of row, which the legacy page counted alike:
//  - the script row, named "-": the whole script (SUCCESS / FAILED, or UNKNOWN when it never ran);
//  - one row per subtest invocation ("login (1)"): SUCCESS / FAILED, or UNKNOWN when skipped (skip/fixme/only);
//  - a checkpoint row per `pass "msg"` / warn inside a subtest, named "<subtest row> [msg]": not a subtest. The runtime
//    records a pass as SUCCESS and a warn as FAILED (the subtest goes on), so a FAILED checkpoint is a warning;
//  - a checkpoint outside any subtest is named "null [msg]" (SeleniumTest.pushResult): a check of the script.
// Scripts, subtests and checks are counted apart; checkpoints hang under their subtest (or script). A script that failed
// outside any subtest ("main flow") is a failure of its own, so a failed run never rates 100%. Pure.
// 6.0.0: a subtest (or script) that passed but fired a warn checkpoint is WARNED: neither passed nor failed. It does
// not count as passed in the rate. Since 6.0.0 the runtime also records it as WARNED, and checkpoints as PASS / WARNING.
import type { SeleniumSubtest, SeleniumSummaryData } from '../api';

export type Outcome = 'passed' | 'failed' | 'warned' | 'notrun';

export interface Counts {
  total: number;
  passed: number;
  failed: number;
  warned: number;
  notrun: number;
}

export interface Row {
  name: string;
  href: string;
  status: string; // as recorded (SUCCESS / FAILED / WARNED / UNKNOWN; checkpoints SUCCESS|PASS / FAILED|WARNING)
  outcome: Outcome;
  error: string;
  time: string;
  checks: Row[]; // checkpoints recorded inside this subtest
  warned?: boolean; // passed, but a warn checkpoint inside it fired: WARNED
}

export interface CheckCounts {
  total: number;
  passed: number;
  warned: number;
}

export interface ScriptBlock {
  node: string;
  run: number; // 1-based
  script: string;
  browser: string;
  outcome: Outcome; // the script row's, else derived from its subtests
  scriptRow: Row | null;
  subtests: Row[];
  counts: Counts; // its subtests
  checks: CheckCounts; // in its subtests and in its main flow
  scriptChecks: Row[]; // pass/warn outside any subtest
  mainFailed: boolean; // the script failed outside any subtest (no failed subtest explains it)
  mainWarned: boolean; // a warn checkpoint fired outside any subtest (and nothing failed): the script is warned
  warned: number; // its subtests that passed with a warn checkpoint (= counts.warned)
  seconds: number;
}

export interface SelSummary {
  blocks: ScriptBlock[];
  scripts: Counts;
  subtests: Counts;
  checks: CheckCounts;
  mainFailures: number; // scripts that failed outside any subtest
  mainWarnedScripts: number; // scripts that warned outside any subtest (and nothing failed)
  warned: number; // subtests that passed with a warn checkpoint (= subtests.warned)
  seconds: number; // the scripts' times added up (concurrent scripts overlap)
}

export const outcomeOf = (status: string): Outcome => {
  const u = (status || '').toUpperCase();
  if (u === 'SUCCESS' || u === 'PASS' || u === 'PASSED') return 'passed';
  if (u === 'FAILED' || u === 'FAIL' || u === 'ERROR' || u === 'WARNING') return 'failed'; // WARNING: a warn checkpoint
  if (u === 'WARNED' || u === 'DEGRADED') return 'warned'; // Δ234: DEGRADED = a 6.0 pre-release sidecar
  return 'notrun';
};

export const seconds = (t: string): number => {
  const m = /^\s*([\d.]+)\s*s?\s*$/.exec(t || '');
  return m ? parseFloat(m[1]) : 0;
};

const empty = (): Counts => ({ total: 0, passed: 0, failed: 0, warned: 0, notrun: 0 });
const add = (c: Counts, o: Outcome) => {
  c.total++;
  c[o]++;
};
const sum = (a: Counts, b: Counts) => {
  a.total += b.total;
  a.passed += b.passed;
  a.failed += b.failed;
  a.warned += b.warned;
  a.notrun += b.notrun;
};

const toRow = (r: SeleniumSubtest): Row => {
  const status = String(r[2] ?? '');
  return {
    name: String(r[0] ?? ''),
    href: r[1] == null || r[1] === '#' ? '' : String(r[1]),
    status,
    outcome: outcomeOf(status),
    error: r[3] == null ? '' : String(r[3]),
    time: r[4] == null ? '' : String(r[4]),
    checks: [],
  };
};

/** One script table (one browser of one script in one run) as script row + subtests with their checkpoints. */
export function block(node: string, run: number, script: string, browser: string, raw: SeleniumSubtest[]): ScriptBlock {
  const rows = (raw || []).map(toRow);
  const scriptRow = rows.find((r) => r.name === '-') ?? null;
  const rest = rows.filter((r) => r !== scriptRow);
  // a checkpoint is "<another row's name> [msg]": its owner is the longest such row (data-driven names nest brackets),
  // looked up by name at each " [" from the right, so a script with thousands of rows stays linear
  const byName = new Map<string, Row>();
  for (const r of rest) if (!byName.has(r.name)) byName.set(r.name, r);
  const owner = (r: Row): Row | null => {
    if (!r.name.endsWith(']')) return null;
    for (let i = r.name.lastIndexOf(' ['); i > 0; i = r.name.lastIndexOf(' [', i - 1)) {
      const o = byName.get(r.name.slice(0, i));
      // the owner is a running subtest's row, "name (n)": never a not-run placeholder such as an unreached `@call` (Δ163p)
      if (o && o !== r && o.name.trimEnd().endsWith(')')) return o;
    }
    return null;
  };
  const subtests: Row[] = [];
  const checkRows: [Row, Row][] = [];
  const scriptChecks: Row[] = [];
  for (const r of rest) {
    if (r.name.startsWith('null [') && r.name.endsWith(']')) {
      scriptChecks.push({ ...r, name: r.name.slice(6, -1), time: '' }); // its recorded time is meaningless
      continue;
    }
    const o = owner(r);
    if (o) checkRows.push([r, o]);
    else subtests.push(r);
  }
  for (const [c, o] of checkRows) o.checks.push({ ...c, name: c.name.slice(o.name.length + 2, -1) });
  // 6.0.0: a subtest that passed but fired a warn checkpoint is warned (a report from before 6.0.0 says SUCCESS)
  let warned = 0;
  for (const st of subtests)
    if ((st.outcome === 'passed' || st.outcome === 'warned') && (st.outcome === 'warned' || st.checks.some((c) => c.outcome !== 'passed'))) {
      st.outcome = 'warned';
      st.warned = true;
      warned++;
    }
  const counts = empty();
  subtests.forEach((s) => add(counts, s.outcome));
  const checks: CheckCounts = { total: 0, passed: 0, warned: 0 };
  for (const c of [...checkRows.map(([c]) => c), ...scriptChecks]) {
    checks.total++;
    if (c.outcome === 'passed') checks.passed++;
    else checks.warned++;
  }
  const recorded: Outcome = scriptRow
    ? scriptRow.outcome
    : counts.failed > 0
      ? 'failed'
      : counts.warned > 0
        ? 'warned'
        : counts.passed > 0
          ? 'passed'
          : 'notrun';
  const secs = scriptRow ? seconds(scriptRow.time) : subtests.reduce((t, s) => t + seconds(s.time), 0);
  const mainFailed = recorded === 'failed' && counts.failed === 0; // no failed subtest explains it
  const mainWarned = !mainFailed && counts.failed === 0 && scriptChecks.some((c) => c.outcome !== 'passed');
  // a script that passed but whose subtests or main flow warned is warned (it recorded SUCCESS before 6.0.0)
  const outcome: Outcome = (recorded === 'passed' || recorded === 'warned') && (warned > 0 || mainWarned || recorded === 'warned') ? 'warned' : recorded;
  return { node, run, script, browser, outcome, scriptRow, subtests, counts, checks, scriptChecks, mainFailed, mainWarned, warned, seconds: secs };
}

export function summarise(data: SeleniumSummaryData): SelSummary {
  const blocks: ScriptBlock[] = [];
  for (const [node, runs] of Object.entries(data.testsMap || {}))
    (runs || []).forEach((run, ri) => {
      for (const [script, browsers] of Object.entries(run || {}))
        for (const [browser, raw] of Object.entries(browsers || {})) blocks.push(block(node, ri + 1, script, browser, raw));
    });
  const scripts = empty();
  const subtests = empty();
  const checks: CheckCounts = { total: 0, passed: 0, warned: 0 };
  let secs = 0;
  let mainFailures = 0;
  let mainWarnedScripts = 0;
  let warned = 0;
  for (const b of blocks) {
    add(scripts, b.outcome);
    sum(subtests, b.counts);
    checks.total += b.checks.total;
    checks.passed += b.checks.passed;
    checks.warned += b.checks.warned;
    if (b.mainFailed) mainFailures++;
    if (b.mainWarned) mainWarnedScripts++;
    warned += b.warned;
    secs += b.seconds;
  }
  return { blocks, scripts, subtests, checks, mainFailures, mainWarnedScripts, warned, seconds: secs };
}

/**
 * Pass rate over what ran: subtests plus main-flow failures and warnings (a run without subtests is rated by its
 * scripts); null if nothing ran. 6.0.0: warned is not passed, so 7 passed + 1 warned rates 87.5%.
 */
export function passRate(s: SelSummary): { rate: number | null; passed: number; failed: number; warned: number; notrun: number } {
  const useScripts = s.subtests.total === 0;
  const passed = useScripts ? s.scripts.passed : s.subtests.passed;
  const failed = useScripts ? s.scripts.failed : s.subtests.failed + s.mainFailures;
  const warned = useScripts ? s.scripts.warned : s.subtests.warned + s.mainWarnedScripts;
  const notrun = useScripts ? s.scripts.notrun : s.subtests.notrun;
  const ran = passed + failed + warned;
  return { rate: ran > 0 ? Math.round((passed * 1000) / ran) / 10 : null, passed, failed, warned, notrun };
}

export type Filter = 'all' | Outcome;

/** The subtests of a block a filter shows; a block whose script failed outside any subtest still shows under "failed". */
export function visible(b: ScriptBlock, f: Filter): { show: boolean; rows: Row[] } {
  if (f === 'all') return { show: true, rows: b.subtests };
  const rows = b.subtests.filter((s) => s.outcome === f);
  // a script failed (or not run) outside any subtest, or a passed script without subtests, still shows its header
  const scriptOnly = b.outcome === f && (f === 'passed' ? b.subtests.length === 0 : b.counts[f] === 0);
  return { show: rows.length > 0 || scriptOnly, rows };
}

/** "1m 23.4s" / "8.3s" */
export function duration(s: number): string {
  if (s < 60) return s.toFixed(1) + 's';
  const m = Math.floor(s / 60);
  if (m < 60) return `${m}m ${(s - m * 60).toFixed(0)}s`;
  return `${Math.floor(m / 60)}h ${m % 60}m`;
}
