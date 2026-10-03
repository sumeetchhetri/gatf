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
// Δ195: the live load view's stream reducer. Pure: frames in, chart series out. No number is recomputed from
// another: a final row carries the frame's numbers (the PerfSummary keys) unchanged; only the error rate is
// derived, with the SLO evaluator's formula (transport + http errors) / requests.
import type { LiveLoadFrame, LiveLoadHello, LiveThreshold } from '../api';

export interface Pt {
  t: number;
  v: number;
}
/** One load case run that has started and not yet ended. */
interface Session {
  key: string;
  startMs: number;
  users: number;
  targetRps?: number;
  running: boolean;
}
/** One final result map of one case run, numbers exactly as the frame carried them. */
export interface FinalRow {
  seq: number;
  t: number;
  scenario: string;
  endpoint: string;
  tool?: string;
  result: number;
  requests?: number;
  rps?: number;
  avgMs?: number;
  p50Ms?: number;
  p90Ms?: number;
  p99Ms?: number;
  maxMs?: number;
  transportErrors?: number;
  httpErrors?: number;
  /** transport + http; absent when the engine reported neither */
  errors?: number;
  /** errors / requests; absent without both */
  errorRate?: number;
}
export interface LiveLoadState {
  thresholds: LiveThreshold[];
  thresholdError?: string;
  lastSeq: number;
  sessions: Session[];
  /** active users summed over running cases, one point per frame */
  users: Pt[];
  /** the target rate summed over running cases that set one */
  target: Pt[];
  finals: FinalRow[];
  /** case labels seen (scenario, and endpoint for an unnamed case), for scoped thresholds */
  cases: string[];
  frames: number;
}
export type LiveAction = { type: 'hello'; hello: LiveLoadHello } | { type: 'frame'; frame: LiveLoadFrame } | { type: 'reset' };

export const MAX_POINTS = 600;
export const MAX_FINALS = 500;
/** Two running samples of one case whose computed starts are this close are the same run (clock jitter). */
export const SAME_RUN_MS = 1000;

export const emptyLiveLoad = (): LiveLoadState => ({ thresholds: [], lastSeq: 0, sessions: [], users: [], target: [], finals: [], cases: [], frames: 0 });

const caseKey = (f: LiveLoadFrame) => (f.scenario ?? '') + '\u0001' + (f.endpoint ?? '');
const cap = <T>(a: T[], n: number) => (a.length > n ? a.slice(a.length - n) : a);
const num = (v: unknown): number | undefined => (typeof v === 'number' && Number.isFinite(v) ? v : undefined);

export function liveLoadReducer(s: LiveLoadState, a: LiveAction): LiveLoadState {
  switch (a.type) {
    case 'reset':
      return { ...emptyLiveLoad(), thresholds: s.thresholds, thresholdError: s.thresholdError, lastSeq: s.lastSeq };
    case 'hello':
      return {
        ...s,
        thresholds: Array.isArray(a.hello.thresholds) ? a.hello.thresholds : [],
        thresholdError: a.hello.error || undefined,
        // the server replays from hello.seq: after a server restart that is below ours, so take it as it is
        lastSeq: Number.isFinite(Number(a.hello.seq)) ? Math.max(0, Number(a.hello.seq)) : s.lastSeq,
      };
    case 'frame':
      return frame(s, a.frame);
  }
}

function frame(s: LiveLoadState, f: LiveLoadFrame): LiveLoadState {
  if (!f || typeof f.seq !== 'number' || f.seq <= s.lastSeq) return s; // a replay after a reconnect: already folded in
  const key = caseKey(f);
  const sessions = s.sessions.map((x) => ({ ...x }));
  let sess = sessions.find((x) => x.key === key && x.running && Math.abs(x.startMs - f.startMs) <= SAME_RUN_MS);
  if (!sess) {
    sess = { key, startMs: f.startMs, users: 0, running: true };
    sessions.push(sess);
  }
  sess.users = f.final ? 0 : Math.max(0, num(f.users) ?? 0);
  sess.targetRps = num(f.targetRps);
  sess.running = !f.final && f.running !== false;
  const live = sessions.filter((x) => x.running);
  const users = cap([...s.users, { t: f.t, v: live.reduce((n, x) => n + x.users, 0) }], MAX_POINTS);
  const tgt = live.filter((x) => x.targetRps != null);
  const target = tgt.length || s.target.length ? cap([...s.target, { t: f.t, v: tgt.reduce((n, x) => n + (x.targetRps ?? 0), 0) }], MAX_POINTS) : s.target;
  let finals = s.finals;
  if (f.final && Array.isArray(f.results)) {
    const rows: FinalRow[] = f.results.map((r) => {
      const te = num(r.transportErrors),
        he = num(r.httpErrors),
        req = num(r.requests);
      const errors = te == null && he == null ? undefined : (te ?? 0) + (he ?? 0);
      return {
        seq: f.seq,
        t: f.t,
        scenario: f.scenario ?? '',
        endpoint: f.endpoint ?? '',
        tool: r.tool ?? f.tool,
        result: r.result ?? 0,
        requests: req,
        rps: num(r.rps),
        avgMs: num(r.avgMs),
        p50Ms: num(r.p50Ms),
        p90Ms: num(r.p90Ms),
        p99Ms: num(r.p99Ms),
        maxMs: num(r.maxMs),
        transportErrors: te,
        httpErrors: he,
        errors,
        errorRate: errors != null && req != null && req > 0 ? errors / req : undefined,
      };
    });
    finals = cap([...s.finals, ...rows], MAX_FINALS);
  }
  const labels = [f.scenario, f.scenario === 'load' ? f.endpoint : undefined].filter((x): x is string => !!x);
  const cases = labels.every((l) => s.cases.includes(l)) ? s.cases : [...s.cases, ...labels.filter((l) => !s.cases.includes(l))];
  return {
    ...s,
    lastSeq: f.seq,
    sessions: sessions.filter((x) => x.running).slice(-200), // ended runs live on in `finals`
    users,
    target,
    finals,
    cases,
    frames: s.frames + 1,
  };
}

/** The SLO case glob (`*`, `?`) as the server matches it (SloThreshold.globToRegex): the whole label. */
export function globMatches(glob: string, label: string): boolean {
  const re = '^' + glob.split('').map((c) => (c === '*' ? '.*' : c === '?' ? '.' : c.replace(/[.+^${}()|[\]\\]/g, '\\$&'))).join('') + '$';
  return new RegExp(re, 's').test(label);
}

/** True when the threshold covers a case in view (global ones always do). */
export function thresholdApplies(t: LiveThreshold, cases: string[]): boolean {
  return !t.scope || cases.some((c) => globMatches(t.scope as string, c));
}

export type ChartId = 'rps' | 'latency' | 'errors' | 'errorRate' | 'users';
export interface RefLine {
  label: string;
  value: number;
}
/** The threshold lines of one chart, in that chart's unit (error rate in %). */
export function refLines(state: LiveLoadState, chart: ChartId): RefLine[] {
  const want = { rps: 'throughput', latency: 'latency', errors: 'count', errorRate: 'rate', users: '' }[chart];
  return state.thresholds
    .filter((t) => t.kind === want && thresholdApplies(t, state.cases))
    .map((t) => ({ label: t.text, value: t.kind === 'rate' ? t.limit * 100 : t.limit }));
}

export interface Series {
  name: string;
  points: Pt[];
}
/** The series of one chart. Load numbers exist once a case ends, so those charts get one point per final result. */
export function seriesFor(state: LiveLoadState, chart: ChartId): Series[] {
  const pick = (name: string, get: (r: FinalRow) => number | undefined, scale = 1): Series => ({
    name,
    points: state.finals.flatMap((r) => {
      const v = get(r);
      return v == null ? [] : [{ t: r.t, v: v * scale }];
    }),
  });
  switch (chart) {
    case 'users':
      return [{ name: 'active users', points: state.users }];
    case 'rps': {
      const out = [pick('rps', (r) => r.rps)];
      if (state.target.length) out.push({ name: 'target rps', points: state.target });
      return out;
    }
    case 'latency':
      return [pick('p50', (r) => r.p50Ms), pick('p90', (r) => r.p90Ms), pick('p99', (r) => r.p99Ms), pick('max', (r) => r.maxMs)].filter(
        (x) => x.points.length > 0,
      );
    case 'errors':
      return [pick('errors', (r) => r.errors)];
    case 'errorRate':
      return [pick('error rate', (r) => r.errorRate, 100)];
  }
}

/** A number as reported: whole numbers as they are, others to at most 3 decimals (the exact value goes in a tooltip). */
export function fmtNum(v: number | undefined): string {
  if (v == null) return '–';
  if (Number.isInteger(v)) return String(v);
  return String(Number(v.toFixed(3)));
}
