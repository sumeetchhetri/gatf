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
// Δ244a (B2, B3, D2): the pieces of the summary line shown at the top of a console run's report. Pure, except
// loadRunCounts, which reads the run's report sidecars through the given fetcher.
//  - The per-script report (.data.json of type selenium-test, playTest's `report`) has the status but no counts and no
//    time. The run's index (playTest's `reportIndex`, a selenium-final sidecar) names the run's summary page(s)
//    (selenium-summary), whose testsMap rows carry every subtest's status and time: the counts come from there, through
//    the same summarise() the Reports tab uses, so both agree.
//  - The error tuple of a failed playTest is [subtest, line, file, message] (+ errorType from Δ244b).
import type { ReportData, SeleniumFinalData, SeleniumSummaryData } from '../api';
import { isSameRunFile, normRunFile } from '../api';
import { reportSidecarUrl } from '../util';
import { summarise } from './selSummary';

export interface RunCounts {
  passed: number;
  failed: number;
  warned: number;
  skipped: number; // subtests that did not run (skip / fixme / only, or after a failure)
  seconds: number;
}

/** The counts of one script's subtests in a selenium-summary (every script's when none matches the name). */
export function countsFor(data: SeleniumSummaryData, script: string): RunCounts | null {
  const s = summarise(data);
  if (s.blocks.length === 0) return null;
  const mine = s.blocks.filter((b) => isSameRunFile(b.script, script) || isSameRunFile(script, b.script));
  const blocks = mine.length > 0 ? mine : s.blocks;
  const out: RunCounts = { passed: 0, failed: 0, warned: 0, skipped: 0, seconds: 0 };
  for (const b of blocks) {
    out.passed += b.counts.passed;
    // a script that failed outside any subtest is a failure too (the Reports tab counts it the same way)
    out.failed += b.counts.failed + (b.mainFailed ? 1 : 0);
    out.warned += b.counts.warned;
    out.skipped += b.counts.notrun;
    out.seconds += b.seconds;
  }
  return out;
}

const dataUrlOf = (p: string) => (/\.data\.json$/i.test(p) ? p : p.replace(/\.html?$/i, '') + '.data.json');

/** Reads the run's index (selenium-final, or a selenium-summary itself) and sums the counts of its last round's
 *  summaries for this script. null when there is no index or it can't be read (an older server): the line then shows
 *  the status and the error only. */
export async function loadRunCounts(
  indexPath: string | undefined | null,
  script: string,
  fetchData: (url: string) => Promise<ReportData>,
): Promise<RunCounts | null> {
  if (!indexPath) return null;
  try {
    const idxUrl = dataUrlOf(indexPath);
    const idx = await fetchData(idxUrl);
    if (idx?.type === 'selenium-summary') return countsFor(idx as SeleniumSummaryData, script);
    if (idx?.type !== 'selenium-final') return null;
    const baseDir = idxUrl.replace(/[^/]*$/, '');
    const pages: string[] = [];
    for (const runs of Object.values((idx as SeleniumFinalData).indexes || {})) {
      for (const name of Object.values(runs || {})) if (name) pages.push(reportSidecarUrl(String(name), baseDir));
    }
    if (pages.length === 0) return null;
    const sums = await Promise.all(pages.map((u) => fetchData(u).catch(() => null)));
    let out: RunCounts | null = null;
    for (const d of sums) {
      if (d?.type !== 'selenium-summary') continue;
      const c = countsFor(d as SeleniumSummaryData, script);
      if (!c) continue;
      out = out
        ? { passed: out.passed + c.passed, failed: out.failed + c.failed, warned: out.warned + c.warned, skipped: out.skipped + c.skipped, seconds: out.seconds + c.seconds }
        : c;
    }
    return out;
  } catch {
    return null;
  }
}

export interface RunError {
  line: number;
  file: string;
  msg: string;
  type?: string; // Δ244b: the exception's simple class name, for errors that aren't GATF's own
}

const TYPE_RE = /^[A-Za-z_$][\w$]*$/;
const asType = (v: unknown): string | undefined => (typeof v === 'string' && TYPE_RE.test(v.trim()) ? v.trim() : undefined);

/** The playTest error tuple as a RunError: [subtest, line, file, message, errorType?]; Δ244b may instead send
 *  `errorType` beside `error`. null when the answer has no tuple. */
export function runErrorOf(d: unknown, script: string): RunError | null {
  const o = (d && typeof d === 'object' ? d : {}) as Record<string, unknown>;
  if (!Array.isArray(o.error)) return null;
  const e = o.error as unknown[];
  const type = asType(o.errorType) ?? asType(e[4]);
  return { line: Number(e[1]), file: normRunFile(e[2]) || script, msg: String(e[3] ?? 'Error'), ...(type ? { type } : {}) };
}

/** D2: "NumberFormatException: empty String" when the error has a type; the message alone otherwise (and when the
 *  server already put the type in front). */
export function errorText(msg: string, type?: string): string {
  if (!type) return msg;
  const m = msg.trimStart();
  return m === type || m.startsWith(type + ':') || m.startsWith(type + ' ') ? msg : type + ': ' + msg;
}

export interface ExcerptLine {
  n: number; // 1-based
  text: string;
  fail: boolean;
}

/** B3: the failing line with `ctx` lines before and after it. Empty when the line isn't in the source. */
export function excerpt(src: string, line: number, ctx = 3): ExcerptLine[] {
  if (!Number.isFinite(line) || line < 1) return [];
  const lines = src.replace(/\r\n?/g, '\n').split('\n');
  if (line > lines.length) return [];
  const from = Math.max(1, line - ctx);
  const to = Math.min(lines.length, line + ctx);
  const out: ExcerptLine[] = [];
  for (let n = from; n <= to; n++) out.push({ n, text: lines[n - 1], fail: n === line });
  return out;
}
