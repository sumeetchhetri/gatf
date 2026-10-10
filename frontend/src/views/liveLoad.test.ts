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
import { describe, it, expect } from 'vitest';
import type { LiveLoadFrame, LiveThreshold } from '../api';
import { emptyLiveLoad, fmtNum, globMatches, liveLoadReducer, refLines, seriesFor, thresholdApplies } from './liveLoad';
import type { LiveLoadState } from './liveLoad';

export const running = (seq: number, t: number, over: Partial<LiveLoadFrame> = {}): LiveLoadFrame => ({
  seq,
  t,
  phase: 'running',
  final: false,
  scenario: 'orders',
  endpoint: 'GET /orders',
  tool: 'wperfk',
  startMs: 1000,
  running: true,
  users: 10,
  elapsedS: (t - 1000) / 1000,
  results: [],
  ...over,
});
// the numbers a PerfSummary would carry for this case (non-round values on purpose)
export const summary = { requests: 4200, rps: 1399.7123, avgMs: 2.75, p50Ms: 2.1, p90Ms: 4.4, p99Ms: 9.93, maxMs: 31, transportErrors: 1, httpErrors: 6 };
export const final = (seq: number, t: number, over: Partial<LiveLoadFrame> = {}): LiveLoadFrame => ({
  ...running(seq, t),
  phase: 'final',
  final: true,
  running: false,
  users: 0,
  results: [{ result: 0, tool: 'wperfk', ...summary }],
  ...over,
});
const th = (text: string, kind: LiveThreshold['kind'], limit: number, scope?: string): LiveThreshold => ({
  text,
  kind,
  limit,
  scope,
  metric: 'x',
  op: '<',
  limitText: String(limit),
});
const fold = (s: LiveLoadState, ...fs: LiveLoadFrame[]) => fs.reduce((a, f) => liveLoadReducer(a, { type: 'frame', frame: f }), s);

describe('Δ195 live load reducer', () => {
  it('tracks active users while a case runs and drops them when it ends', () => {
    let s = fold(emptyLiveLoad(), running(1, 1000), running(2, 6000, { users: 12 }));
    expect(s.sessions).toHaveLength(1);
    expect(s.users.map((p) => p.v)).toEqual([10, 12]);
    s = fold(s, final(3, 9000));
    expect(s.sessions).toHaveLength(0);
    expect(s.users.at(-1)).toEqual({ t: 9000, v: 0 });
  });

  it('keeps the final numbers exactly as the frame (the PerfSummary keys) carried them', () => {
    const s = fold(emptyLiveLoad(), running(1, 1000), final(2, 5000));
    expect(s.finals).toHaveLength(1);
    const r = s.finals[0];
    for (const [k, v] of Object.entries(summary)) expect(r[k as keyof typeof r]).toBe(v);
    expect(r.errors).toBe(7);
    expect(r.errorRate).toBe(7 / 4200);
    expect(seriesFor(s, 'rps')[0].points).toEqual([{ t: 5000, v: 1399.7123 }]);
    expect(seriesFor(s, 'latency').map((x) => [x.name, x.points[0].v])).toEqual([
      ['p50', 2.1],
      ['p90', 4.4],
      ['p99', 9.93],
      ['max', 31],
    ]);
    expect(seriesFor(s, 'errorRate')[0].points[0].v).toBeCloseTo((7 / 4200) * 100, 12);
  });

  it('leaves out what the engine did not report', () => {
    const s = fold(emptyLiveLoad(), final(1, 5000, { results: [{ result: 0, requests: 10, rps: 5 }] }));
    const r = s.finals[0];
    expect(r.p99Ms).toBeUndefined();
    expect(r.errors).toBeUndefined();
    expect(r.errorRate).toBeUndefined();
    expect(seriesFor(s, 'latency')).toEqual([]);
    expect(seriesFor(s, 'errors')[0].points).toEqual([]);
  });

  it('ignores replayed frames after a reconnect and frames older than hello', () => {
    let s = liveLoadReducer(emptyLiveLoad(), { type: 'hello', hello: { thresholds: [], seq: 5 } });
    s = fold(s, running(4, 1000), running(6, 2000), running(6, 2000), final(7, 3000), final(7, 3000));
    expect(s.frames).toBe(2);
    expect(s.finals).toHaveLength(1);
  });

  it('sums users over concurrent cases and tells runs of one case apart by their start', () => {
    let s = fold(
      emptyLiveLoad(),
      running(1, 1000, { users: 5 }),
      running(2, 1100, { scenario: 'login', endpoint: 'POST /login', users: 3, startMs: 1100 }),
      running(3, 1200, { users: 7, startMs: 1100 + 5000 }),
    );
    expect(s.sessions).toHaveLength(3);
    expect(s.users.at(-1)?.v).toBe(15);
    s = fold(s, running(4, 6000, { users: 6, startMs: 1003 })); // jitter: the same run as the first
    expect(s.sessions).toHaveLength(3);
    expect(s.users.at(-1)?.v).toBe(16);
  });

  it('sums the target rate of running cases', () => {
    const s = fold(emptyLiveLoad(), running(1, 1000, { targetRps: 100 }), running(2, 1100, { scenario: 'b', targetRps: 50, startMs: 1100 }));
    expect(seriesFor(s, 'rps').map((x) => x.name)).toEqual(['rps', 'target rps']);
    expect(s.target.at(-1)?.v).toBe(150);
  });

  it('reset clears the charts but keeps the thresholds and the sequence', () => {
    let s = liveLoadReducer(emptyLiveLoad(), { type: 'hello', hello: { thresholds: [th('p95 < 300ms', 'latency', 300)], seq: 0 } });
    s = fold(s, running(1, 1000), final(2, 2000));
    s = liveLoadReducer(s, { type: 'reset' });
    expect(s.finals).toEqual([]);
    expect(s.users).toEqual([]);
    expect(s.thresholds).toHaveLength(1);
    expect(fold(s, final(2, 2000)).finals).toEqual([]);
  });

  it('caps the kept points', () => {
    let s = emptyLiveLoad();
    for (let i = 1; i <= 700; i++) s = fold(s, running(i, 1000 + i));
    expect(s.users).toHaveLength(600);
    expect(s.users[0].t).toBe(1101);
  });

  it('puts each threshold on its chart, in that chart unit, scoped ones only for matching cases', () => {
    let s = liveLoadReducer(emptyLiveLoad(), {
      type: 'hello',
      hello: {
        seq: 0,
        thresholds: [
          th('p95 < 300ms', 'latency', 300),
          th('rps >= 200', 'throughput', 200),
          th('error_rate <= 1%', 'rate', 0.01),
          th('errors < 5', 'count', 5),
          th('login*: p99 < 1s', 'latency', 1000, 'login*'),
        ],
      },
    });
    s = fold(s, running(1, 1000));
    expect(refLines(s, 'latency')).toEqual([{ label: 'p95 < 300ms', value: 300 }]);
    expect(refLines(s, 'rps')).toEqual([{ label: 'rps >= 200', value: 200 }]);
    expect(refLines(s, 'errorRate')).toEqual([{ label: 'error_rate <= 1%', value: 1 }]);
    expect(refLines(s, 'errors')).toEqual([{ label: 'errors < 5', value: 5 }]);
    expect(refLines(s, 'users')).toEqual([]);
    s = fold(s, running(2, 1100, { scenario: 'login-api', startMs: 1100 }));
    expect(refLines(s, 'latency').map((l) => l.value)).toEqual([300, 1000]);
  });

  it('matches an unnamed case by METHOD path, as the SLO gate labels it', () => {
    const s = fold(emptyLiveLoad(), running(1, 1000, { scenario: 'load', endpoint: 'GET /health' }));
    expect(thresholdApplies(th('GET /h*: max < 1s', 'latency', 1000, 'GET /h*'), s.cases)).toBe(true);
  });

  it('globs like the server: whole label, * and ?, everything else literal', () => {
    expect(globMatches('ord*', 'orders')).toBe(true);
    expect(globMatches('ord?rs', 'orders')).toBe(true);
    expect(globMatches('ord', 'orders')).toBe(false);
    expect(globMatches('a.c', 'abc')).toBe(false);
    expect(globMatches('(x)+', '(x)+')).toBe(true);
  });

  it('after a server restart (hello seq below ours) new frames are folded in again', () => {
    let s = fold(emptyLiveLoad(), running(499, 1000), final(500, 2000));
    s = liveLoadReducer(s, { type: 'hello', hello: { thresholds: [], seq: 0 } });
    expect(s.lastSeq).toBe(0);
    s = fold(s, running(1, 3000, { startMs: 3000 }), final(2, 4000, { startMs: 3000 }));
    expect(s.finals).toHaveLength(2);
  });

  it('a bad hello keeps the view usable', () => {
    const s = liveLoadReducer(emptyLiveLoad(), { type: 'hello', hello: { thresholds: undefined as unknown as LiveThreshold[], error: 'bad spec', seq: NaN } });
    expect(s.thresholds).toEqual([]);
    expect(s.thresholdError).toBe('bad spec');
    expect(s.lastSeq).toBe(0);
  });

  it('formats numbers without changing whole values', () => {
    expect(fmtNum(4200)).toBe('4200');
    expect(fmtNum(1399.7123)).toBe('1399.712');
    expect(fmtNum(2.1)).toBe('2.1');
    expect(fmtNum(undefined)).toBe('–');
  });
});
