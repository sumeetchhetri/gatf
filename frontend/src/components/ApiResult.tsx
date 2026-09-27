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
import { useState } from 'react';
import type { TestCaseReport } from '../api';
import { fmtMs } from '../util';
import DbChecks from './DbChecks';

export function apiStatusClass(s: string): string {
  const u = (s || '').toLowerCase();
  if (u === 'success' || u === 'pass' || u === 'passed') return 'st-pass';
  if (u === 'skipped' || u === 'skip') return 'st-warn';
  return 'st-fail';
}

// Q2: copy the report's cURL line — it pastes into bash and imports back via Import → cURL.
function CopyButton({ text }: { text: string }) {
  const [done, setDone] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(text);
      setDone(true);
      setTimeout(() => setDone(false), 1500);
    } catch {
      /* clipboard unavailable (insecure context) — the text is selectable below */
    }
  };
  return (
    <button className="btn ghost small" onClick={copy} title="Copy as cURL">
      {done ? 'Copied' : 'Copy'}
    </button>
  );
}

// OA2 contract detail (ContractCheck.detail(): "contract <op>:\n  <pointer>: ..."), shown whatever failed first —
// failureReason stays with the first failure (e.g. InvalidStatusCode), the per-pointer lines are appended to errorText.
const CONTRACT_DETAIL = /(^|\n)contract [^\n]*:\n {2}/;
export function contractDetail(r: Pick<TestCaseReport, 'errorText' | 'failureReason'>): string | null {
  if (!r.errorText) return null;
  const m = CONTRACT_DETAIL.exec(r.errorText);
  if (m) return r.errorText.slice(m.index + m[1].length);
  return r.failureReason === 'ContractViolation' ? r.errorText : null;
}

// Renders one API test-case result: status line (optional), error, cURL, request/response, server logs.
// Shared by the report viewer (ApiReportView) and the Play result panel in the test-case editor, so the
// two show identical detail. The Play/Replay controls are supplied by the caller, not this component.
export default function ApiResult({ r, showStatus }: { r: TestCaseReport; showStatus?: boolean }) {
  const reqHdr = r.requestHeaders;
  const resHdr = r.responseHeaders || r.resHeaders;
  const time = r.averageExecutionTime ?? r.executionTime;
  const contract = contractDetail(r);
  return (
    <div className="api-result">
      {showStatus && (
        <div className="api-result-status">
          <span className={'st-badge ' + apiStatusClass(r.status)}>{r.status || '—'}</span>
          {r.method && <span className="mono muted small">{r.method}</span>}
          {(r.actualUrl || r.url) && (
            <span className="mono small ellipsis" style={{ maxWidth: 360 }} title={r.actualUrl || r.url}>
              {r.actualUrl || r.url}
            </span>
          )}
          {r.responseStatusCode != null && <span className="mono small">code {r.responseStatusCode}</span>}
          {time != null && <span className="mono muted small">{fmtMs(time)}</span>}
        </div>
      )}
      {(r.error || r.errorText || r.failureReason) && (
        <div className="view-error" style={{ margin: '0 0 10px' }}>
          {r.failureReason && r.error ? r.failureReason + ': ' + r.error : r.failureReason || r.error || r.errorText}
          {contract && <pre className="body-pre">{contract}</pre>}
        </div>
      )}
      <DbChecks checks={r.dbChecks} />
      {r.curlCmd && (
        <>
          <div className="hdr-title">
            cURL <CopyButton text={r.curlCmd} />
          </div>
          <pre className="body-pre">{r.curlCmd}</pre>
        </>
      )}
      {reqHdr && (
        <>
          <div className="hdr-title">Request headers</div>
          <pre className="body-pre">{reqHdr}</pre>
        </>
      )}
      {r.requestContent && (
        <>
          <div className="hdr-title">Request body {r.requestContentType ? `(${r.requestContentType})` : ''}</div>
          <pre className="body-pre">{r.requestContent}</pre>
        </>
      )}
      {resHdr && (
        <>
          <div className="hdr-title">Response headers</div>
          <pre className="body-pre">{resHdr}</pre>
        </>
      )}
      {r.responseContent && (
        <>
          <div className="hdr-title">Response body {r.responseContentType ? `(${r.responseContentType})` : ''}</div>
          <pre className="body-pre">{r.responseContent}</pre>
        </>
      )}
      {r.serverLogs && (
        <>
          <div className="hdr-title">Server logs</div>
          <pre className="body-pre">{r.serverLogs}</pre>
        </>
      )}
    </div>
  );
}
