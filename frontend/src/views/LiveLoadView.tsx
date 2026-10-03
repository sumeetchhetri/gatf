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
// Δ195: live charts of a load run (throughput, latency percentiles, errors, active users) with the Δ169 SLO
// thresholds as reference lines, fed by GET /loadlive (SSE). The stream is opened while the view is shown, which is
// what turns Δ170 sampling on, so open it before starting the run.
import { useEffect, useReducer, useRef, useState } from 'react';
import { loadLiveUrl } from '../api';
import type { LiveLoadFrame, LiveLoadHello } from '../api';
import { emptyLiveLoad, fmtNum, liveLoadReducer, refLines, seriesFor } from './liveLoad';
import type { ChartId, LiveLoadState, RefLine, Series } from './liveLoad';

/** The parts of EventSource the view uses (tests pass a fake). */
export interface LiveSource {
  onopen: ((e: Event) => void) | null;
  onerror: ((e: Event) => void) | null;
  onmessage: ((e: MessageEvent) => void) | null;
  addEventListener(type: string, l: (e: MessageEvent) => void): void;
  close(): void;
  /** 2 (CLOSED) when the browser gave up, e.g. after a 401 or 503 */
  readyState?: number;
}
export type SourceFactory = (url: string) => LiveSource;
const browserSource: SourceFactory = (url) => new EventSource(url) as unknown as LiveSource;

// Series hues in fixed order (never cycled); threshold lines are neutral dashes, not status colours.
const HUES = ['var(--accent)', 'var(--purple)', 'var(--cm-number)', 'var(--cm-string)'];

const CHARTS: { id: ChartId; title: string; unit: string }[] = [
  { id: 'rps', title: 'Throughput', unit: 'req/s' },
  { id: 'latency', title: 'Latency', unit: 'ms' },
  { id: 'errors', title: 'Errors', unit: 'count' },
  { id: 'errorRate', title: 'Error rate', unit: '%' },
  { id: 'users', title: 'Active users', unit: 'users' },
];

export function LiveChart({ title, unit, series, lines }: { title: string; unit: string; series: Series[]; lines: RefLine[] }) {
  const [hover, setHover] = useState<number | null>(null);
  const W = 360,
    H = 150,
    padL = 44,
    padR = 8,
    padT = 8,
    padB = 18;
  const pts = series.flatMap((s) => s.points);
  if (pts.length === 0) {
    return (
      <figure className="ll-chart" aria-label={title}>
        <figcaption className="small">
          {title} <span className="muted">({unit})</span>
        </figcaption>
        <div className="view-note muted small">{unit === 'users' ? 'Waiting for a load case…' : 'Shown when a load case ends.'}</div>
        {lines.length > 0 && <div className="muted small mono">{lines.map((l) => l.label).join(' · ')}</div>}
      </figure>
    );
  }
  const t0 = Math.min(...pts.map((p) => p.t)),
    t1 = Math.max(...pts.map((p) => p.t));
  const maxY = Math.max(1e-9, ...pts.map((p) => p.v), ...lines.map((l) => l.value)) * 1.1;
  const x = (t: number) => (t1 === t0 ? (padL + W - padR) / 2 : padL + ((t - t0) / (t1 - t0)) * (W - padL - padR));
  const y = (v: number) => padT + (1 - v / maxY) * (H - padT - padB);
  const ticks = [0, 0.5, 1].map((f) => maxY * f);
  // hover: the nearest sample time across every series
  const times = [...new Set(pts.map((p) => p.t))].sort((a, b) => a - b);
  const onMove = (e: React.MouseEvent<SVGRectElement>) => {
    const r = e.currentTarget.getBoundingClientRect();
    const px = r.width > 0 ? ((e.clientX - r.left) / r.width) * W : padL;
    let best = times[0];
    for (const t of times) if (Math.abs(x(t) - px) < Math.abs(x(best) - px)) best = t;
    setHover(best);
  };
  const at = hover == null ? [] : series.map((s) => ({ name: s.name, p: s.points.filter((p) => p.t === hover).pop() })).filter((r) => r.p);
  return (
    <figure className="ll-chart" aria-label={title}>
      <figcaption className="small">
        {title} <span className="muted">({unit})</span>
        {series.length > 1 && (
          <span className="ll-legend">
            {series.map((s, i) => (
              <span key={s.name} className="muted">
                <i style={{ background: HUES[i % HUES.length] }} /> {s.name}
              </span>
            ))}
          </span>
        )}
      </figcaption>
      <svg className="load-chart" viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`${title} chart`} style={{ height: 'auto' }}>
        {ticks.map((tv, i) => (
          <g key={i}>
            <line x1={padL} y1={y(tv)} x2={W - padR} y2={y(tv)} className="lc-grid" />
            <text x={padL - 4} y={y(tv) + 3} className="lc-axis" textAnchor="end">
              {fmtNum(Number(tv.toPrecision(3)))}
            </text>
          </g>
        ))}
        {lines.map((l, i) => (
          <g key={'l' + i} data-testid="slo-line">
            <line x1={padL} y1={y(l.value)} x2={W - padR} y2={y(l.value)} stroke="var(--muted)" strokeWidth={1} strokeDasharray="4 3" />
            <text x={W - padR} y={y(l.value) - 3} className="lc-axis" textAnchor="end">
              {l.label}
            </text>
          </g>
        ))}
        {series.map((s, i) => {
          const c = HUES[i % HUES.length];
          const d = s.points.map((p, j) => (j === 0 ? 'M' : 'L') + x(p.t).toFixed(1) + ' ' + y(p.v).toFixed(1)).join(' ');
          return (
            <g key={s.name}>
              {s.points.length > 1 && <path d={d} fill="none" stroke={c} strokeWidth={2} />}
              {s.points.length <= 40 && s.points.map((p, j) => <circle key={j} cx={x(p.t)} cy={y(p.v)} r={3} fill={c} stroke="var(--panel)" strokeWidth={1.5} />)}
            </g>
          );
        })}
        {hover != null && <line x1={x(hover)} y1={padT} x2={x(hover)} y2={H - padB} stroke="var(--muted)" strokeWidth={1} />}
        <rect x={0} y={0} width={W} height={H} fill="transparent" onMouseMove={onMove} onMouseLeave={() => setHover(null)} />
      </svg>
      {hover != null && at.length > 0 && (
        <div className="ll-tip small mono" role="status">
          {new Date(hover).toLocaleTimeString()} · {at.map((r) => `${r.name} ${fmtNum(r.p?.v)}`).join(' · ')}
        </div>
      )}
    </figure>
  );
}

function FinalTable({ state }: { state: LiveLoadState }) {
  if (state.finals.length === 0) return null;
  const rows = [...state.finals].reverse();
  const cell = (v: number | undefined) => (
    <td className="num mono" title={v == null ? 'not reported' : String(v)}>
      {fmtNum(v)}
    </td>
  );
  return (
    <div className="tbl-scroll" style={{ maxHeight: 240, marginTop: 8 }}>
      <table className="grid-table" aria-label="Final load results">
        <thead>
          <tr>
            <th>Case</th>
            <th>Tool</th>
            <th className="num">Requests</th>
            <th className="num">RPS</th>
            <th className="num">Avg ms</th>
            <th className="num">p50</th>
            <th className="num">p90</th>
            <th className="num">p99</th>
            <th className="num">Max</th>
            <th className="num">Transport err</th>
            <th className="num">HTTP err</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.seq + ':' + r.result}>
              <td className="mono ellipsis" title={r.endpoint}>
                {r.scenario || r.endpoint}
                {r.result > 0 ? ` #${r.result + 1}` : ''}
              </td>
              <td className="mono">{r.tool ?? ''}</td>
              {cell(r.requests)}
              {cell(r.rps)}
              {cell(r.avgMs)}
              {cell(r.p50Ms)}
              {cell(r.p90Ms)}
              {cell(r.p99Ms)}
              {cell(r.maxMs)}
              {cell(r.transportErrors)}
              {cell(r.httpErrors)}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/**
 * The live view. `runKey` changes when a new run starts (the charts start empty again); `source` is for tests.
 */
export default function LiveLoadView({ runKey = 0, source = browserSource }: { runKey?: number; source?: SourceFactory }) {
  const [state, dispatch] = useReducer(liveLoadReducer, undefined, emptyLiveLoad);
  const [conn, setConn] = useState<'connecting' | 'live' | 'retrying' | 'closed'>('connecting');
  const first = useRef(true);

  useEffect(() => {
    let es: LiveSource;
    try {
      es = source(loadLiveUrl());
    } catch {
      setConn('retrying');
      return;
    }
    es.onopen = () => setConn('live');
    // EventSource reconnects by itself, resuming with Last-Event-ID; it gives up for good on a 401 or 503
    es.onerror = () => setConn(es.readyState === 2 ? 'closed' : 'retrying');
    es.addEventListener('hello', (e) => {
      try {
        dispatch({ type: 'hello', hello: JSON.parse(e.data) as LiveLoadHello });
        setConn('live');
      } catch {
        /* a malformed hello: keep the previous thresholds */
      }
    });
    es.onmessage = (e) => {
      try {
        dispatch({ type: 'frame', frame: JSON.parse(e.data) as LiveLoadFrame });
      } catch {
        /* skip a malformed frame */
      }
    };
    return () => es.close();
  }, [source]);

  useEffect(() => {
    if (first.current) {
      first.current = false;
      return;
    }
    dispatch({ type: 'reset' });
  }, [runKey]);

  const running = state.sessions.length;
  return (
    <section className="view-section live-load" aria-label="Live load">
      <h3>
        Live load{' '}
        <span className="muted small">
          {conn === 'live' ? (running > 0 ? `${running} case(s) running` : state.finals.length ? `${state.finals.length} result(s)` : 'connected') : conn === 'retrying' ? 'reconnecting…' : conn === 'closed' ? 'disconnected (log in again or close other live views, then reload)' : 'connecting…'}
        </span>
      </h3>
      {state.thresholdError && <div className="view-error small">SLO thresholds not drawn: {state.thresholdError}</div>}
      <div className="ll-grid">
        {CHARTS.map((c) => (
          <LiveChart key={c.id} title={c.title} unit={c.unit} series={seriesFor(state, c.id)} lines={refLines(state, c.id)} />
        ))}
      </div>
      <FinalTable state={state} />
      <div className="view-note muted small">
        Active users update every sampling interval while a case runs; throughput, latency and errors come from the load engine
        when each case ends, so each finished case adds one point. The table shows those numbers as the report does.
      </div>
      <style>{`.live-load .ll-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(320px,1fr));gap:12px}
.live-load .ll-chart{margin:0;min-width:0}.live-load .ll-legend{margin-left:8px}.live-load .ll-legend span{margin-right:8px}
.live-load .ll-legend i{display:inline-block;width:10px;height:2px;vertical-align:middle}.live-load .ll-tip{margin-top:2px}`}</style>
    </section>
  );
}
