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
import { useEffect, useRef, useState } from 'react';
import { api, isSameRunFile, normRunFile, playTestReport } from '../api';
import { toLf } from '../editor/eol';
import ReportViewer from '../views/ReportViewer';
import DebugCodeView from './DebugCodeView';
import LivePane from './LivePane';
import RunSummary from './RunSummary';
import { errorText, runErrorOf, type RunError } from '../report/runSummary';

type RunReport = NonNullable<ReturnType<typeof playTestReport>>;

type Status = 'starting' | 'running' | 'paused' | 'done' | 'failed';

/** Δ243b (item 6): how often the report overlay re-reads a report whose trace video / coverage are still coming */
export const REPORT_REFRESH_MS = 2000;

// Runs a single .sel test via /reports?action=playTest and tracks the live line + pause state by polling
// pausedLineNo. Pause-on-element (pauseElSearch/unPauseElSearch), Restart Subtest and Stop mirror the
// classic console's run controls.
export default function SelRunner({
  filePath,
  code,
  onExit,
  onFinished,
  embedded = false,
  onOpenTrace,
  onOpenLine,
}: {
  filePath: string;
  code: string;
  onExit: () => void;
  /** M15: called once when the run ends (passed, failed or stopped) — the editor's watch mode queues re-runs on it */
  onFinished?: (ok: boolean) => void;
  /** M15: shown beside the editor (watch mode): no "Back to editor" */
  embedded?: boolean;
  /** Δ243b: the report overlay's trace links */
  onOpenTrace?: (url: string) => void;
  /** Δ244a (D1): open a file of the run at a line (the failure row and the report's failing line); else onExit */
  onOpenLine?: (file: string, line: number) => void;
}) {
  const [status, setStatus] = useState<Status>('starting');
  const [msg, setMsg] = useState('Starting run…');
  const [currentLine, setCurrentLine] = useState<number | null>(null);
  const [pauseLabel, setPauseLabel] = useState<'Pause' | 'Continue' | 'Pausing…' | 'Resuming…'>('Pause');
  const [errLine, setErrLine] = useState<RunError | null>(null);
  // Δ244a (B3): the failing file's text, for the report's excerpt (the script itself, or an import read once)
  const [errSrc, setErrSrc] = useState<string | null>(null);
  // Δ243b (item 4): the file shown in the code view — null = the script itself, else an imported file paused in
  const [shown, setShown] = useState<{ file: string; code: string | null; err?: string } | null>(null);
  const shownRef = useRef<string | null>(null);
  const srcCache = useRef(new Map<string, string>());
  // Δ243b (items 5, 6): this run's report, shown in an overlay when the run ends
  const [report, setReport] = useState<RunReport | null>(null);
  const [reportOpen, setReportOpen] = useState(true);
  const [reportUrl, setReportUrl] = useState<string | null>(null);
  const seenRunningRef = useRef(false);

  const pollRef = useRef<number | null>(null);
  const doneRef = useRef(false);

  const stopPolling = () => {
    if (pollRef.current != null) {
      clearInterval(pollRef.current);
      pollRef.current = null;
    }
  };
  const finish = (s: Status, m: string) => {
    if (doneRef.current) return;
    doneRef.current = true;
    stopPolling();
    setStatus(s);
    setMsg(m);
    setCurrentLine(null);
    showFile(null); // Δ243b: the run left every file: back to the script
    onFinished?.(s === 'done');
  };

  // Δ243b (item 4): show the file the run is paused in. An import is read once (api.readSel) and cached; a file that
  // can't be read keeps its name in the header, with the reason, and no highlight in the wrong file.
  const showFile = (file: string | null) => {
    const f = file && !isSameRunFile(file, filePath) ? normRunFile(file) : null;
    if (f === shownRef.current) return;
    shownRef.current = f;
    if (!f) { setShown(null); return; }
    const cached = srcCache.current.get(f);
    if (cached != null) { setShown({ file: f, code: cached }); return; }
    setShown({ file: f, code: null });
    // an older server's base-stripped path (a leading separator, then Common.sel) is relative once that separator goes
    const readPath = /^[a-z]:\//i.test(f) ? f : f.replace(/^\/+/, '');
    api
      .readSel(readPath)
      .then((src) => {
        const c = toLf(src);
        srcCache.current.set(f, c);
        if (shownRef.current === f) setShown({ file: f, code: c });
      })
      .catch((e) => { if (shownRef.current === f) setShown({ file: f, code: null, err: String(e?.message ?? e) }); });
  };

  useEffect(() => {
    // fire the run (resolves on completion) …
    api
      .playTest(filePath, '')
      .then((d) => {
        if (doneRef.current) return;
        // Δ243b (item 5): Δ243a names this run's own report (success and failure); an older server doesn't
        const rep = playTestReport(d);
        if (rep) { setReport(rep); setReportUrl(rep.data); setReportOpen(true); }
        const re = runErrorOf(d, filePath);
        if (re) {
          setErrLine(re);
          loadErrSource(re.file);
          // Δ244a (D2): the exception's type in front of its message, when the server sends it (Δ244b)
          finish('failed', 'Run failed — ' + errorText(String((d.error as unknown[])[3] ?? 'error'), re.type));
        } else if (d.error && typeof d.error === 'string') {
          finish('failed', d.error);
        } else {
          finish('done', rep ? 'Run complete.' : 'Run complete — see the Reports tab.');
        }
      })
      .catch((e) => !doneRef.current && finish('failed', e.message));

    // … and poll the paused line / state alongside it
    pollRef.current = window.setInterval(() => {
      api
        .pausedLine()
        .then((d) => {
          if (doneRef.current) return;
          // Δ243a: running:false (and phase "report") from the last step until the next run starts; before this run has
          // been seen running, that is still the previous run's state
          if (d.running === false || d.phase === 'report') {
            // completion is reported by the playTest promise; just stop tracking the line
            setCurrentLine(null);
            // Δ243b (item 6): the steps are over but playTest hasn't answered: the report is being written
            if (seenRunningRef.current) {
              showFile(null);
              setStatus('running');
              setMsg('Writing report…');
            }
            return;
          }
          seenRunningRef.current = true;
          const line = typeof d.line === 'number' ? d.line : -1;
          if (d.is_paused === true && line > 0) {
            // Δ243b (item 4): the pause may be inside an imported file (pausedLineNo.file)
            showFile(normRunFile(d.file) || null);
            const inImport = !isSameRunFile(d.file, filePath);
            setCurrentLine(line);
            setPauseLabel('Continue');
            setStatus('paused');
            setMsg('Paused at line ' + line + (inImport ? ' in ' + normRunFile(d.file) : '') + '.');
          } else if (d.is_paused === true && line === -1) {
            setPauseLabel('Pausing…');
            setStatus('running');
          } else if (d.is_paused === false && line > 0) {
            setPauseLabel('Resuming…');
            setStatus('running');
          } else {
            setCurrentLine(null);
            showFile(null);
            setPauseLabel('Pause');
            setStatus('running');
            setMsg('Running…');
          }
        })
        .catch(() => {
          /* transient — keep polling */
        });
    }, 1000);

    return () => {
      doneRef.current = true;
      stopPolling();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Δ244a (B3): the text of the file a failure is in, for the excerpt under the report's summary line
  const loadErrSource = (file: string) => {
    if (isSameRunFile(file, filePath)) { setErrSrc(toLf(code)); return; }
    const f = normRunFile(file);
    const cached = srcCache.current.get(f);
    if (cached != null) { setErrSrc(cached); return; }
    const readPath = /^[a-z]:\//i.test(f) ? f : f.replace(/^\/+/, '');
    api.readSel(readPath).then((src) => { const c = toLf(src); srcCache.current.set(f, c); setErrSrc(c); }).catch(() => setErrSrc(null));
  };
  const openLine = (file: string, line: number) => {
    // D1: a file of this run, as the Test Files view knows it: the script itself, else the import's relative path
    const f = isSameRunFile(file, filePath) ? filePath : normRunFile(file).replace(/^\/+/, '');
    if (onOpenLine) onOpenLine(f, line);
    else onExit();
  };

  const togglePause = () => {
    if (pauseLabel === 'Pause') {
      setPauseLabel('Pausing…');
      api.pauseEl(true).catch(() => {});
    } else if (pauseLabel === 'Continue') {
      setPauseLabel('Resuming…');
      api.pauseEl(false).catch(() => {});
    }
  };
  const restart = () => api.restartSubtest().catch((e) => setMsg('Restart failed: ' + e.message));
  const stop = () => {
    api.stopRun().catch(() => {});
    finish('done', 'Stopped.');
  };

  const running = status === 'running' || status === 'paused';

  return (
    <div className="dbg">
      <div className="dbg-bar">
        <button className="btn small" title="Pause / continue on the next element search" disabled={!running} onClick={togglePause}>
          {pauseLabel === 'Continue' ? '▶ ' + pauseLabel : '⏸ ' + pauseLabel}
        </button>
        <button className="btn small" title="Restart the current subtest" disabled={!running} onClick={restart}>
          ⟳ Restart subtest
        </button>
        <button className="btn small" title="Stop the run" disabled={!running} onClick={stop}>
          ⏹ Stop
        </button>
        <button className="btn ghost small" onClick={onExit}>
          Close
        </button>
        <span className={'exec-status exec-' + (status === 'done' ? 'done' : status === 'failed' ? 'failed' : running ? 'running' : 'starting')}
          data-testid="run-status">
          {(status === 'starting' || msg === 'Writing report…') && <span className="spinner" />}
          {msg}
        </span>
        {/* Δ243b (item 4): which file the code view shows */}
        <span className="run-file mono small muted" data-testid="run-file" title={shown ? shown.file : filePath}>
          {shown ? shown.file + ' (imported)' : filePath}
        </span>
      </div>
      {errLine && (
        <div className="tf-problems">
          {/* Δ244a (D1): opens the failing file at the failing line (highlighted), not just the editor */}
          {/* the row is not itself a button (an a11y nested-interactive error with Report inside): the line is one
              button, Report its sibling; a click anywhere else on the row opens the line too, as before */}
          <div className="tf-problem" data-testid="run-fail-row" onClick={() => openLine(errLine.file, errLine.line)}>
            <button
              type="button"
              className="tf-problem-open"
              title={'Open ' + errLine.file + ' at line ' + errLine.line}
              onClick={(e) => {
                e.stopPropagation();
                openLine(errLine.file, errLine.line);
              }}
            >
              <span className="tf-problem-ln">L{errLine.line}</span>
              <span className="tf-problem-msg">
                {errLine.file}: {errorText(errLine.msg, errLine.type)}
              </span>
            </button>
            {report && (
              <button
                className="btn ghost small tf-problem-report"
                title="Show this run's report"
                onClick={(e) => {
                  e.stopPropagation();
                  setReportUrl(report.data);
                  setReportOpen(true);
                }}
              >
                Report
              </button>
            )}
          </div>
        </div>
      )}
      {(status === 'done' || status === 'failed') && (
        <div className="dbg-file">
          {report && !reportOpen && (
            <button className="btn small" style={{ marginRight: 8 }} onClick={() => setReportOpen(true)}>
              Show report
            </button>
          )}
          {report && (
            <a className="btn ghost small" style={{ marginRight: 8 }} href={report.html} target="_blank" rel="noopener">
              Open in new tab ↗
            </a>
          )}
          <button className="btn ghost small" onClick={() => (window.location.hash = '#/reports')}>
            Open Reports →
          </button>
          {!embedded && (
            <button className="btn ghost small" style={{ marginLeft: 8 }} onClick={onExit}>
              Back to editor
            </button>
          )}
        </div>
      )}
      {shown && shown.code == null && (
        <div className="view-note muted small" data-testid="run-file-note">
          {shown.err ? `Paused in ${shown.file}; it could not be opened (${shown.err}).` : `Opening ${shown.file}…`}
        </div>
      )}
      <div className={'run-body' + (report && reportOpen ? ' run-body-report' : '')}>
      <div className="dbg-split">
        <DebugCodeView
          code={shown ? shown.code ?? '' : toLf(code)}
          currentLine={shown && shown.code == null ? null : currentLine}
          breakpoints={new Set()}
          debuggableLines={null}
          onToggleBreakpoint={() => {}}
          showBreakpoints={false}
        />
        <LivePane file={filePath} active={status === 'starting' || running} />
      </div>
      {report && reportOpen && reportUrl && (
        // Δ243b (item 5): this run's report over the runner panel; nothing here takes focus (Watch keeps the editor's)
        <div className="run-report" data-testid="run-report" role="region" aria-label="Run report">
          {/* Δ244a (B1): the runner bar above has the report links; the overlay keeps only its × */}
          <div className="run-report-bar small">
            <b>Report</b>
            <button className="btn ghost small" title="Hide the report" aria-label="Hide the report" onClick={() => setReportOpen(false)}>×</button>
          </div>
          {reportUrl === report.data && (
            <RunSummary
              ok={status === 'done'}
              script={filePath}
              indexPath={report.index}
              err={errLine}
              source={errSrc}
              onOpenLine={openLine}
            />
          )}
          <ReportViewer
            script={reportUrl === report.data ? 'hidden' : 'collapsed'}
            dataUrl={reportUrl}
            onBack={() => (window.location.hash = '#/reports')}
            onOpenTrace={(u) => onOpenTrace?.(u)}
            onOpenReport={setReportUrl}
            refreshMs={REPORT_REFRESH_MS}
          />
        </div>
      )}
      </div>
      <div className="view-note muted small">
        Runs the whole script; the current line highlights while it executes. <b>Pause</b> stops at the next
        element lookup so you can inspect the browser, then <b>Continue</b>. The run's report opens here when it ends,
        and stays in the <b>Reports</b> tab.
      </div>
    </div>
  );
}
