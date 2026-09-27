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
import type { DbCheck } from '../api';
import { fmtMs } from '../util';

export function dbCheckState(c: DbCheck): 'pass' | 'fail' | 'skip' {
  if (c.skipped) return 'skip';
  return c.passed ? 'pass' : 'fail';
}

// Δ185: a test case's database assertions — the masked query and binds, expected vs actual (first rows), timings.
export default function DbChecks({ checks }: { checks?: DbCheck[] }) {
  if (!checks || checks.length === 0) return null;
  return (
    <div className="db-checks">
      <div className="hdr-title">Database checks</div>
      {checks.map((c, i) => {
        const st = dbCheckState(c);
        const cols = c.columns && c.columns.length ? c.columns : Object.keys((c.rows && c.rows[0]) || {});
        return (
          <div key={i} className="db-check" data-state={st} style={{ marginBottom: 10 }}>
            <div className="api-result-status">
              <span className={'st-badge ' + (st === 'pass' ? 'st-pass' : st === 'skip' ? 'st-warn' : 'st-fail')}>
                {st === 'pass' ? 'ok' : st === 'skip' ? 'skipped' : 'failed'}
              </span>
              <span className="mono small">{c.dataSource + (c.collection ? '/' + c.collection : '')}</span>
              {c.name && <span className="small">{c.name}</span>}
              {c.rowCount != null && <span className="mono muted small">{c.rowCount} row(s)</span>}
              {c.durationMs != null && <span className="mono muted small">{fmtMs(c.durationMs)}</span>}
              {c.attempts != null && c.attempts > 1 && <span className="mono muted small">{c.attempts} attempts</span>}
            </div>
            {c.query && <pre className="body-pre">{c.query}</pre>}
            {c.binds && Object.keys(c.binds).length > 0 && (
              <div className="mono small">
                binds: {Object.entries(c.binds).map(([k, v]) => ':' + k + ' = ' + v).join(', ')}
              </div>
            )}
            {c.expected && c.expected.length > 0 && <div className="small">expected: {c.expected.join('; ')}</div>}
            {c.message && <div className={st === 'fail' ? 'view-error' : 'small muted'}>{c.message}</div>}
            {c.mismatches && c.mismatches.length > 1 && (
              <ul className="small">
                {c.mismatches.map((m, j) => (
                  <li key={j}>{m}</li>
                ))}
              </ul>
            )}
            {c.rows && c.rows.length > 0 && (
              <table className="grid-table">
                <thead>
                  <tr>
                    {cols.map((k) => (
                      <th key={k}>{k}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {c.rows.map((row, j) => (
                    <tr key={j}>
                      {cols.map((k) => (
                        <td key={k} className="mono">
                          {row[k] == null ? 'null' : String(row[k])}
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
            {c.rows && c.rowCount != null && c.rowCount > c.rows.length && (
              <div className="small muted">… {c.rowCount - c.rows.length} more row(s)</div>
            )}
          </div>
        );
      })}
    </div>
  );
}
