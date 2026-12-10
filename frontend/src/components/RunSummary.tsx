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
import { useEffect, useState } from 'react';
import { api } from '../api';
import { duration } from '../report/selSummary';
import { errorText, excerpt, loadRunCounts, type RunCounts, type RunError } from '../report/runSummary';

// Δ244a (B2, B3): the top of the report a console run shows when it ends. One line with the status, the script's
// subtests passed / failed / warned / skipped and the total time; on a failure, the failing line (a link that opens
// it in the editor) with its error, and that line with 3 lines before and after it, read from the script. The report
// below it no longer reprints the whole script.
export default function RunSummary({
  ok,
  script,
  indexPath,
  err,
  source,
  onOpenLine,
}: {
  ok: boolean;
  script: string;
  /** playTest's reportIndex: the run's selenium-final page, whose summary page(s) hold the counts */
  indexPath?: string | null;
  err: RunError | null;
  /** the failing file's text (null while it is read, or when it can't be) */
  source: string | null;
  onOpenLine?: (file: string, line: number) => void;
}) {
  const [counts, setCounts] = useState<RunCounts | null>(null);
  useEffect(() => {
    let live = true;
    loadRunCounts(indexPath, script, api.reportData).then((c) => live && setCounts(c));
    return () => {
      live = false;
    };
  }, [indexPath, script]);
  const lines = err && source != null ? excerpt(source, err.line) : [];
  return (
    <div className="run-summary" data-testid="run-summary">
      <div className="run-summary-line small">
        <span className={'st-badge ' + (ok ? 'st-pass' : 'st-fail')} data-testid="run-summary-status">
          {ok ? 'PASSED' : 'FAILED'}
        </span>
        {counts && (
          <span className="run-summary-counts" data-testid="run-summary-counts">
            <span className="st-pass">{counts.passed} passed</span>
            <span className="st-fail">{counts.failed} failed</span>
            <span className="st-warn">{counts.warned} warned</span>
            <span className="muted">{counts.skipped} skipped</span>
            <span className="muted" title="total time">{duration(counts.seconds)}</span>
          </span>
        )}
      </div>
      {err && (
        <div className="run-summary-fail small" data-testid="run-summary-fail">
          {onOpenLine && Number.isFinite(err.line) && err.line > 0 ? (
            <button className="linkish mono" title="Open this line in the editor" onClick={() => onOpenLine(err.file, err.line)}>
              {err.file}:{err.line}
            </button>
          ) : (
            <span className="mono">
              {err.file}
              {Number.isFinite(err.line) && err.line > 0 ? ':' + err.line : ''}
            </span>
          )}
          <span className="st-fail run-summary-err">{errorText(err.msg, err.type)}</span>
        </div>
      )}
      {lines.length > 0 && (
        <pre className="body-pre run-excerpt mono" data-testid="run-excerpt" tabIndex={0} aria-label={'Failing line ' + err!.line + ' of ' + err!.file}>
          {lines.map((l) => (
            <div key={l.n} className={'run-excerpt-line' + (l.fail ? ' fail' : '')} data-fail={l.fail || undefined}>
              <span className="run-excerpt-n">{l.n}</span>
              {l.text || ' '}
            </div>
          ))}
        </pre>
      )}
    </div>
  );
}
