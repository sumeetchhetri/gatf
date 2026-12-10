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
import { useEffect, useMemo, useState } from 'react';
import { api } from '../api';
import TraceChecksPanel from '../components/TraceChecksPanel';
import RaiseDefect from '../components/RaiseDefect';
import { reportHtmlUrl, reportSidecarUrl } from '../util';
import type {
  MergedIndexData,
  ReportData,
  SeleniumSummaryData,
  SeleniumTestData,
  SeleniumFinalData,
  ApiReportData,
  ApiIndexData,
  LoadReportData,
  DistributedLoadData,
  TAReportData,
} from '../api';
import ApiReportView from './ApiReportView';
import LoadReportView from './LoadReportView';
import DistributedLoadView from './DistributedLoadView';
import TAReportView from './TAReportView';
import MergedReportView from './MergedReportView';
import RunInsights from '../components/RunInsights';
import { isRunResults } from '../report/results';
import { duration, passRate, summarise, visible, type Counts, type Filter } from '../report/selSummary';
import { degradedLine } from '../trace/degraded';

function statusClass(s: string): string {
  const u = (s || '').toUpperCase();
  if (u === 'SUCCESS' || u === 'PASS' || u === 'PASSED') return 'st-pass';
  if (u === 'FAILED' || u === 'FAIL' || u === 'ERROR') return 'st-fail';
  return 'st-warn';
}

// Δ163p (bug 9): counts first. Subtests, scripts and checks are counted apart (report/selSummary.ts); the counts filter
// the tables; checkpoints (pass "…" inside a subtest) sit under their subtest instead of passing for a second subtest.
// 6.0: warned = passed, but a warn checkpoint fired; neither passed nor failed (the run still exits 0 by default)
const WARNED_TIP = 'passed, but a warn checkpoint fired: not a failure, and not counted as passed in the pass rate';

function CountChips({ c, label, extra, extraWarn }: { c: Counts; label: string; extra?: string | null; extraWarn?: string | null }) {
  return (
    <div className="rv-stat" data-testid={'sel-count-' + label.toLowerCase()}>
      <div className="rv-stat-label">{label}</div>
      <div className="rv-stat-num">{c.total}</div>
      <div className="rv-stat-parts small">
        <span className="st-pass">{c.passed} passed</span>
        <span className="st-fail">{c.failed} failed</span>
        {c.warned > 0 && (
          <span className="st-warn" title={WARNED_TIP}>
            {c.warned} warned
          </span>
        )}
        <span className="muted">{c.notrun} not run</span>
      </div>
      {extra && <div className="rv-stat-parts small st-fail">{extra}</div>}
      {extraWarn && <div className="rv-stat-parts small st-warn">{extraWarn}</div>}
    </div>
  );
}

/** One checkpoint: a PASS / WARN tag, then its message (the subtest's own name stays in its own column). */
function CheckLine({ c }: { c: { name: string; outcome: string } }) {
  const ok = c.outcome === 'passed';
  return (
    <div className={'rv-check small ' + (ok ? 'st-pass' : 'st-warn')} data-testid="sel-check">
      <span className={'rv-check-tag ' + (ok ? 'st-pass' : 'st-warn')}>{ok ? 'PASS' : 'WARN'}</span>
      <span className="rv-check-msg">{c.name}</span>
    </div>
  );
}

function SummaryView({
  data,
  baseDir,
  onOpenReport,
}: {
  data: SeleniumSummaryData;
  baseDir: string;
  onOpenReport: (dataUrl: string) => void;
}) {
  const s = useMemo(() => summarise(data), [data]);
  const [filter, setFilter] = useState<Filter>('all');
  // over what ran: subtests plus scripts that failed outside any subtest (verifier round: a failed run never rates 100%)
  const pr = passRate(s);
  const all = pr.passed + pr.failed + pr.warned + pr.notrun;
  const pct = (n: number) => (all > 0 ? (n * 100) / all : 0) + '%';
  const anyFail = pr.failed > 0 || s.scripts.failed > 0;
  const anyWarned = pr.warned > 0 || s.scripts.warned > 0;
  const failedN = s.subtests.failed + s.mainFailures;
  const plural = (n: number) => `${n} script${n === 1 ? '' : 's'}`;
  const multi = new Set(s.blocks.map((b) => b.node + '|' + b.run)).size > 1;
  const chips: [Filter, string, number][] = [
    ['all', 'All', s.subtests.total],
    ['failed', 'Failed', failedN],
    ['warned', 'Warned', s.subtests.warned + s.mainWarnedScripts],
    ['passed', 'Passed', s.subtests.passed],
    ['notrun', 'Not run', s.subtests.notrun],
  ];
  const open = (href: string) => onOpenReport(reportSidecarUrl(href, baseDir));
  let lastGroup = '';
  return (
    <div className="rv-summary">
      <div className="rv-sumbar" data-testid="sel-counts">
        <CountChips
          c={s.subtests}
          label="Subtests"
          extra={s.mainFailures > 0 ? `+ ${plural(s.mainFailures)} failed outside any subtest` : null}
          extraWarn={s.mainWarnedScripts > 0 ? `+ ${plural(s.mainWarnedScripts)} warned outside any subtest` : null}
        />
        <CountChips c={s.scripts} label="Scripts" />
        {s.checks.total > 0 && (
          <div className="rv-stat" data-testid="sel-count-checks">
            <div className="rv-stat-label" title='pass "…" and warn checkpoints recorded by the scripts'>Checks</div>
            <div className="rv-stat-num">{s.checks.total}</div>
            <div className="rv-stat-parts small">
              <span className="st-pass">{s.checks.passed} passed</span>
              {s.checks.warned > 0 && <span className="st-warn">{s.checks.warned} warned</span>}
            </div>
          </div>
        )}
        <div className="rv-stat rv-stat-rate" data-testid="sel-pass-rate">
          <div className="rv-stat-label">Pass rate</div>
          <div className={'rv-stat-num ' + (anyFail ? 'st-fail' : anyWarned ? 'st-warn' : 'st-pass')}>{pr.rate == null ? '—' : pr.rate + '%'}</div>
          <div
            className="rv-rate-bar"
            role="img"
            aria-label={`${pr.passed} passed, ${pr.failed} failed, ${pr.warned} warned, ${pr.notrun} not run`}
          >
            <span className="rv-rate-pass" style={{ width: pct(pr.passed) }} />
            <span className="rv-rate-fail" style={{ width: pct(pr.failed) }} />
            <span className="rv-rate-warned" style={{ width: pct(pr.warned) }} />
            <span className="rv-rate-notrun" style={{ width: pct(pr.notrun) }} />
          </div>
        </div>
        <div className="rv-stat">
          <div className="rv-stat-label" title="the scripts' run times added up; scripts that ran in parallel overlap">Script time</div>
          <div className="rv-stat-num">{duration(s.seconds)}</div>
          {data.attempt > 0 && <div className="rv-stat-parts small muted">retry attempt {data.attempt}</div>}
        </div>
      </div>
      {degradedLine(data.degraded) && (
        <div className="view-note small warn-badge" data-testid="sel-degraded">
          {degradedLine(data.degraded)}
        </div>
      )}
      <div className="rv-filters" role="group" aria-label="Show subtests">
        {chips.map(([f, label, n]) => (
          <button
            key={f}
            className={'btn small rv-filter rv-filter-' + f + (filter === f ? ' on' : '')}
            aria-pressed={filter === f}
            onClick={() => setFilter(f)}
          >
            {label} <span className="rv-filter-n">{n}</span>
          </button>
        ))}
      </div>
      {s.blocks.map((b, bi) => {
        const v = visible(b, filter);
        if (!v.show) return null;
        const group = b.node + '|' + b.run;
        const head = group !== lastGroup ? (lastGroup = group) : null;
        return (
          <div className="rv-block" key={bi}>
            {head && (multi || bi === 0) && (
              <div className="rv-node-head">
                Node: {b.node} · Run {b.run}
              </div>
            )}
            <div className="rv-script-head">
              <span
                className={'st-badge ' + (b.outcome === 'passed' ? 'st-pass' : b.outcome === 'failed' ? 'st-fail' : 'st-warn')}
                title={b.outcome === 'warned' ? WARNED_TIP : undefined}
              >
                {b.outcome === 'passed' ? 'PASSED' : b.outcome === 'failed' ? 'FAILED' : b.outcome === 'warned' ? 'WARNED' : 'NOT RUN'}
              </span>
              {b.scriptRow?.href ? (
                <button className="linkish rv-script-name" onClick={() => open(b.scriptRow!.href)}>
                  {b.script}
                </button>
              ) : (
                <span className="rv-script-name">{b.script}</span>
              )}
              <span className="muted small">{b.browser}</span>
              <span className="rv-script-counts small" data-testid="sel-script-counts">
                {b.counts.total} subtest{b.counts.total === 1 ? '' : 's'}: <span className="st-pass">{b.counts.passed} passed</span> ·{' '}
                <span className="st-fail">{b.counts.failed} failed</span>
                {b.counts.warned > 0 && (
                  <>
                    {' '}
                    · <span className="st-warn">{b.counts.warned} warned</span>
                  </>
                )}{' '}
                · <span className="muted">{b.counts.notrun} not run</span>
                {b.checks.total > 0 && <span className="muted"> · {b.checks.total} check{b.checks.total === 1 ? '' : 's'}</span>}
                {b.mainFailed && <span className="st-fail"> · failed outside any subtest</span>}
                {b.mainWarned && <span className="st-warn"> · warned outside any subtest</span>}
              </span>
              <span className="num mono small rv-script-time">{duration(b.seconds)}</span>
            </div>
            {b.mainFailed && b.scriptRow?.error && <div className="rv-script-error small">{b.scriptRow.error}</div>}
            {b.scriptChecks.length > 0 && (
              <div className="rv-script-checks" title="checkpoints recorded outside any subtest">
                {b.scriptChecks.map((c, ci) => (
                  <CheckLine key={ci} c={c} />
                ))}
              </div>
            )}
            {v.rows.length > 0 && (
              <table className="grid-table">
                <thead>
                  <tr>
                    <th>Subtest</th>
                    <th>Status</th>
                    <th className="num">Time</th>
                    <th>Checks and errors</th>
                  </tr>
                </thead>
                <tbody>
                  {v.rows.map((r, i) => (
                    <tr key={i} className={r.warned ? 'st-warn' : statusClass(r.status)}>
                      <td className="rv-subtest-name">
                        {r.href ? (
                          <button className="linkish mono" onClick={() => open(r.href)}>
                            {r.name}
                          </button>
                        ) : (
                          <span className="mono">{r.name}</span>
                        )}
                      </td>
                      <td>
                        {r.warned ? (
                          <span className="st-badge st-warn" title={WARNED_TIP}>
                            WARNED
                          </span>
                        ) : (
                          <span className={'st-badge ' + statusClass(r.status)}>{r.outcome === 'notrun' ? 'NOT RUN' : r.status}</span>
                        )}
                      </td>
                      <td className="num mono">{r.time}</td>
                      <td className="rv-checkcell">
                        {r.checks.map((c, ci) => (
                          <CheckLine key={ci} c={c} />
                        ))}
                        {(r.error || r.outcome === 'notrun') && (
                          <div className="rv-err small">{r.error || 'Not reached'}</div>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        );
      })}
      {s.blocks.length === 0 && <div className="view-note">This run produced no selenium results.</div>}
      {s.blocks.length > 0 && filter !== 'all' && s.blocks.every((b) => !visible(b, filter).show) && (
        <div className="view-note">No {filter === 'notrun' ? 'subtests that did not run' : filter + ' subtests'} in this run.</div>
      )}
    </div>
  );
}

/** Δ244a (B3): how a selenium-test report shows its script: collapsed behind "Show script" (the Reports tab), or not at
 *  all (the report a console run shows when it ends: its summary has the failing lines instead) */
export type ScriptMode = 'collapsed' | 'hidden';

function TestView({
  data,
  baseDir,
  onOpenTrace,
  script = 'collapsed',
}: {
  data: SeleniumTestData;
  baseDir: string;
  onOpenTrace: (url: string) => void;
  script?: ScriptMode;
}) {
  const logs =
    typeof data.logs === 'string' ? data.logs : data.logs == null ? '' : JSON.stringify(data.logs, null, 2);
  // tracePath / screenshot are report-relative names (the report lives in the run's session folder, so they must
  // resolve against the report's own folder; '/reports/' + name missed that folder and 404'd).
  const traceUrl = data.tracePath ? reportHtmlUrl(data.tracePath, baseDir) : null;
  const shotUrl = data.screenshot ? reportHtmlUrl(data.screenshot, baseDir) : null;
  return (
    <div className="rv-test-detail">
      <div className="rv-test-status">
        <span className={'st-badge ' + (data.status ? 'st-pass' : 'st-fail')}>
          {data.status ? 'SUCCESS' : 'FAILED'}
        </span>
        {traceUrl && (
          <button className="btn small" onClick={() => onOpenTrace(traceUrl)}>
            Open in Trace Viewer
          </button>
        )}
        {!data.status && (
          <RaiseDefect
            report={{
              status: 'Failed',
              workflowName: data.selFileName,
              testIdentifier: data.selFileName,
              error: 'Selenium script failed: ' + data.selFileName,
              errorText: logs.slice(-4000),
            }}
          />
        )}
      </div>

      {shotUrl && (
        <figure className="rv-shot">
          <figcaption className="rv-code-title">Failure screenshot</figcaption>
          <a href={shotUrl} target="_blank" rel="noreferrer">
            <img src={shotUrl} alt="Screenshot taken when the step failed" />
          </a>
        </figure>
      )}

      {data.checks && <TraceChecksPanel checks={data.checks} />}

      {script === 'collapsed' && <h3 className="rv-code-title mono">{data.selFileName}</h3>}
      {script === 'collapsed' && (
        <details className="rv-details" data-testid="rv-script">
          <summary>Show script</summary>
          <pre className="body-pre" tabIndex={0} aria-label={'Script ' + data.selFileName}>{data.selCode}</pre>
        </details>
      )}

      {data.javaCode && (
        <details className="rv-details">
          <summary className="mono">{data.javaFileName || 'Generated Java'}</summary>
          <pre className="body-pre" tabIndex={0} aria-label="Generated Java">{data.javaCode}</pre>
        </details>
      )}

      {logs && (
        <>
          <h3 className="rv-code-title">Logs</h3>
          <pre className="body-pre" tabIndex={0} aria-label="Logs">{logs}</pre>
        </>
      )}
    </div>
  );
}

function FinalView({
  data,
  baseDir,
  onOpenReport,
}: {
  data: SeleniumFinalData;
  baseDir: string;
  onOpenReport: (dataUrl: string) => void;
}) {
  const nodes = Object.entries(data.indexes || {});
  return (
    <div className="rv-final">
      <div className="muted small">{data.dt}</div>
      {degradedLine(data.degraded) && (
        <div className="view-note small warn-badge" data-testid="final-degraded">
          {degradedLine(data.degraded)}
        </div>
      )}
      {nodes.map(([node, runs]) => (
        <div className="rv-node" key={node}>
          <div className="rv-node-head">Node: {node}</div>
          <ul className="rv-final-list">
            {Object.entries(runs || {}).map(([run, htmlName]) => (
              <li key={run}>
                <button className="linkish mono" onClick={() => onOpenReport(reportSidecarUrl(String(htmlName), baseDir))}>
                  Run {run} — {String(htmlName)}
                </button>
              </li>
            ))}
          </ul>
        </div>
      ))}
      {nodes.length === 0 && <div className="view-note">No runs recorded.</div>}
    </div>
  );
}

export default function ReportViewer({
  dataUrl,
  onBack,
  onOpenTrace,
  onOpenReport,
  refreshMs,
  refreshForMs = 120_000,
  script,
}: {
  dataUrl: string;
  onBack: () => void;
  onOpenTrace: (url: string) => void;
  onOpenReport: (dataUrl: string) => void;
  /** Δ243b: re-fetch every refreshMs while the report is missing or says pendingAssets (trace video and coverage
   *  that Δ243a finishes after the run), for at most refreshForMs. Off when absent. */
  refreshMs?: number;
  refreshForMs?: number;
  /** Δ244a (B3): how a selenium-test report shows its script (default: collapsed behind "Show script") */
  script?: ScriptMode;
}) {
  const [data, setData] = useState<ReportData | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [polling, setPolling] = useState(!!refreshMs && refreshMs > 0); // Δ243b
  // directory of the current report, used to resolve its intra-report links
  const baseDir = dataUrl.replace(/[^/]*$/, '');

  useEffect(() => {
    setLoading(true);
    setError(null);
    setData(null);
    api
      .reportData(dataUrl)
      .then(setData)
      .catch((e) => setError(e.message))
      .finally(() => setLoading(false));
  }, [dataUrl]);

  // Δ243b: a run's own report, opened as the run ends: its page may not be written yet, and its late links (trace
  // video, coverage) arrive in the background. Quiet re-fetches: no Loading…, and data replaced only when it changed.
  useEffect(() => {
    if (!refreshMs || refreshMs <= 0) return;
    const until = Date.now() + refreshForMs;
    let last = '';
    let stopped = false;
    let busy = false;
    setPolling(true);
    const stop = () => { stopped = true; window.clearInterval(timer); setPolling(false); };
    const timer = window.setInterval(() => {
      if (stopped || busy) return;
      if (Date.now() > until) { stop(); return; }
      busy = true;
      api
        .reportData(dataUrl)
        .then((d) => {
          if (stopped) return;
          const j = JSON.stringify(d);
          if (j !== last) { last = j; setData(d); setError(null); setLoading(false); }
          if (!(d as { pendingAssets?: unknown })?.pendingAssets) stop();
        })
        .catch(() => { /* not written yet: keep trying until the deadline */ })
        .finally(() => { busy = false; });
    }, refreshMs);
    return () => { stopped = true; window.clearInterval(timer); };
  }, [dataUrl, refreshMs, refreshForMs]);

  const title =
    data?.type === 'selenium-summary'
      ? 'Selenium run summary'
      : data?.type === 'selenium-test'
        ? 'Selenium test'
        : data?.type === 'selenium-final'
          ? 'Selenium index'
          : data?.type === 'api-report'
            ? 'API test report'
            : data?.type === 'api-index'
              ? 'API test index'
              : data?.type === 'load-report'
                ? 'Load test report'
                : data?.type === 'load-distributed'
                  ? 'Distributed load report'
                  : data?.type === 'ta-report'
                    ? 'Test analysis'
                    : data?.type === 'merged-index'
                      ? 'Merged report'
                      : isRunResults(data)
                        ? 'Run results'
                        : 'Report';

  return (
    <div className="view">
      <div className="view-head">
        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
          <button className="btn ghost small" onClick={onBack}>
            &#8592; Reports
          </button>
          <h2>{title}</h2>
        </div>
        {/\.data\.json$/.test(dataUrl) && (
          <a className="btn ghost small" href={dataUrl.replace(/\.data\.json$/, '.html')} target="_blank" rel="noopener">
            Legacy HTML &#8599;
          </a>
        )}
      </div>

      {loading && <div className="view-note">Loading…</div>}
      {error && polling && <div className="view-note">Waiting for the report to be written…</div>}
      {data && polling && !!(data as { pendingAssets?: unknown }).pendingAssets && (
        <div className="view-note muted small" data-testid="report-pending">
          Trace video and coverage are still being written; their links appear here when ready.
        </div>
      )}
      {error && !polling && (
        <div className="view-error">
          Could not load report data ({error}). Reports generated before this build have no{' '}
          <code>.data.json</code> sidecar — open the legacy HTML instead.
        </div>
      )}

      {data && !loading && isRunResults(data) && <RunInsights data={data} baseDir={baseDir} onOpenTrace={onOpenTrace} />}
      {data && !loading && !isRunResults(data) && (
        <>
          {data.type === 'selenium-summary' && (
            <SummaryView data={data as SeleniumSummaryData} baseDir={baseDir} onOpenReport={onOpenReport} />
          )}
          {data.type === 'selenium-test' && (
            <TestView data={data as SeleniumTestData} baseDir={baseDir} onOpenTrace={onOpenTrace} script={script} />
          )}
          {data.type === 'selenium-final' && (
            <FinalView data={data as SeleniumFinalData} baseDir={baseDir} onOpenReport={onOpenReport} />
          )}
          {data.type === 'api-report' && <ApiReportView data={data as ApiReportData} />}
          {data.type === 'api-index' && <ApiReportView data={data as ApiIndexData} />}
          {data.type === 'load-report' && (
            <LoadReportView data={data as LoadReportData} baseDir={baseDir} onOpenReport={onOpenReport} />
          )}
          {data.type === 'load-distributed' && (
            <DistributedLoadView data={data as DistributedLoadData} baseDir={baseDir} onOpenReport={onOpenReport} />
          )}
          {data.type === 'ta-report' && <TAReportView data={data as TAReportData} />}
          {data.type === 'merged-index' && (
            <MergedReportView
              data={data as MergedIndexData}
              baseDir={baseDir}
              onOpenReport={onOpenReport}
              onOpenTrace={onOpenTrace}
            />
          )}
          {![
            'selenium-summary',
            'selenium-test',
            'selenium-final',
            'api-report',
            'api-index',
            'load-report',
            'load-distributed',
            'ta-report',
            'merged-index',
          ].includes(data.type) && (
            <>
              <div className="view-note muted small">
                No React viewer for “{data.type}” reports yet — raw data below.
              </div>
              <pre className="body-pre">{JSON.stringify(data, null, 2)}</pre>
            </>
          )}
        </>
      )}
    </div>
  );
}
