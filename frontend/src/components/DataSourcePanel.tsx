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
import type {
  DataSourceInfo,
  DataSourceQueryRequest,
  DataSourceQueryResult,
  DataSourcesIndex,
  DataSourceTestResult,
} from '../api';

// Δ201: the data-source panel in the config view: every configured data source (URL masked, never the password),
// "Test connection", and a read-only query console (one SELECT, a row cap and a timeout). The server enforces all
// of it; the check below only refuses early, so a typo doesn't need a round trip.

const WRITE_WORDS =
  /\b(insert|update|delete|merge|upsert|replace\s+into|create|alter|drop|truncate|rename|grant|revoke|into|lock|call|exec|execute|copy|for\s+update)\b/i;
const READ_START = /^(select|with|values|table|show|explain|describe|desc)\b/i;

/** Strips comments and quoted text, so a keyword inside a string literal doesn't count. */
function codeOnly(sql: string): string {
  return sql
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/--[^\n]*/g, ' ')
    .replace(/'(?:[^']|'')*'/g, "''")
    .replace(/"(?:[^"]|"")*"/g, '""');
}

/** Null when the text looks like a single read-only SQL query, else why not. */
export function selectOnlyProblem(sql: string): string | null {
  const code = codeOnly(sql).trim();
  if (!code) return 'Enter a query';
  const body = code.replace(/;\s*$/, '');
  if (body.includes(';')) return 'One statement only';
  if (!READ_START.test(body.replace(/^\(+\s*/, ''))) return 'The console runs SELECT queries only';
  if (WRITE_WORDS.test(body)) return 'The console never writes: remove the data-changing keyword';
  return null;
}

export interface DataSourcePanelProps {
  load?: () => Promise<DataSourcesIndex>;
  test?: (name: string) => Promise<DataSourceTestResult>;
  query?: (req: DataSourceQueryRequest) => Promise<DataSourceQueryResult>;
}

/** Δ213: the console queries jdbc and mongo; store kinds (cassandra, redis, valkey, ...) are listed only. */
function queryable(kind: string): boolean {
  return kind === 'jdbc' || kind === 'mongo';
}

function cell(v: unknown): string {
  if (v == null) return 'NULL';
  if (typeof v === 'object') return JSON.stringify(v);
  return String(v);
}

export default function DataSourcePanel({
  load = api.dataSources,
  test = api.dataSourceTest,
  query = api.dataSourceQuery,
}: DataSourcePanelProps) {
  const [idx, setIdx] = useState<DataSourcesIndex | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [tests, setTests] = useState<Record<string, DataSourceTestResult | 'busy'>>({});
  const [ds, setDs] = useState('');
  const [sql, setSql] = useState('');
  const [coll, setColl] = useState('');
  const [maxRows, setMaxRows] = useState(100);
  const [busy, setBusy] = useState(false);
  const [res, setRes] = useState<DataSourceQueryResult | null>(null);

  useEffect(() => {
    load()
      .then((d) => {
        setIdx(d);
        const first = (d.dataSources || []).find((x) => queryable(x.kind));
        if (first) setDs(first.name);
      })
      .catch((e) => setErr((e as Error).message));
  }, [load]);

  const sources: DataSourceInfo[] = idx?.dataSources ?? [];
  const current = sources.find((s) => s.name === ds);
  const isMongo = current?.kind === 'mongo';
  const problem = current && !isMongo ? selectOnlyProblem(sql) : !sql.trim() ? 'Enter a query' : null;

  const runTest = (name: string) => {
    setTests((t) => ({ ...t, [name]: 'busy' }));
    test(name)
      .then((r) => setTests((t) => ({ ...t, [name]: r })))
      .catch((e) => setTests((t) => ({ ...t, [name]: { ok: false, message: (e as Error).message } })));
  };

  const run = () => {
    if (!current || problem) return;
    setBusy(true);
    setRes(null);
    query({ name: current.name, query: sql, collection: isMongo ? coll : undefined, maxRows, timeoutSec: 10 })
      .then(setRes)
      .catch((e) => setRes({ error: (e as Error).message }))
      .finally(() => setBusy(false));
  };

  if (err) return <div className="view-error">Could not load the data sources ({err}).</div>;
  if (!idx) return <div className="view-note">Loading data sources…</div>;

  return (
    <div className="dsp">
      {idx.profile && (
        <div className={'view-note small' + (idx.protected ? ' dsp-protected' : ' muted')} role="status">
          Environment profile <strong>{idx.profile}</strong>
          {idx.protected ? ' is protected: fixtures never write here, whatever allowWrites says.' : '.'}
        </div>
      )}
      {sources.length === 0 ? (
        <div className="view-note muted">No data sources yet. Add one under Data Sources below.</div>
      ) : (
        <table className="grid-table" aria-label="data sources">
          <thead>
            <tr>
              <th>Name</th>
              <th>Kind</th>
              <th>URL</th>
              <th>User</th>
              <th>Writes</th>
              <th>
                <span className="sr-only">Test</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {sources.map((s) => {
              const t = tests[s.name];
              return (
                <tr key={s.name}>
                  <td className="mono">{s.name}</td>
                  <td>{s.kind}</td>
                  <td className="mono ellipsis" style={{ maxWidth: 280 }} title={s.url ?? ''}>
                    {s.url ?? '—'}
                  </td>
                  <td>{s.user ?? '—'}</td>
                  <td>{s.allowWrites ? 'allowed' : 'read-only'}</td>
                  <td>
                    <button className="btn small" disabled={t === 'busy'} onClick={() => runTest(s.name)}>
                      {t === 'busy' ? 'Testing…' : 'Test connection'}
                    </button>
                    {t && t !== 'busy' && (
                      <div className={'small ' + (t.ok ? 'cfg-ok' : 'view-error')} role="status">
                        {t.ok ? '✓ ' : '✗ '}
                        {t.message ?? t.error}
                      </div>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}

      {sources.some((s) => queryable(s.kind)) && (
        <div className="dsp-console">
          <h4>Query console (read-only)</h4>
          <div className="cfg-bar">
            <select className="sf-input" aria-label="console data source" value={ds} onChange={(e) => setDs(e.target.value)}>
              {sources
                .filter((s) => queryable(s.kind))
                .map((s) => (
                  <option key={s.name} value={s.name}>
                    {s.name}
                  </option>
                ))}
            </select>
            {isMongo && (
              <input
                className="sf-input"
                aria-label="collection"
                placeholder="collection"
                value={coll}
                onChange={(e) => setColl(e.target.value)}
              />
            )}
            <label className="small muted">
              rows{' '}
              <input
                className="sf-input"
                type="number"
                min={1}
                max={500}
                aria-label="max rows"
                value={maxRows}
                onChange={(e) => setMaxRows(Math.max(1, Math.min(500, Number(e.target.value) || 1)))}
                style={{ width: 70 }}
              />
            </label>
          </div>
          <textarea
            className="cfg-raw mono"
            aria-label="query"
            spellCheck={false}
            rows={4}
            placeholder={isMongo ? '{"status": "NEW"}  or  [{"$match": {...}}]' : 'select * from orders where status = \'NEW\''}
            value={sql}
            onChange={(e) => setSql(e.target.value)}
          />
          <div className="cfg-bar">
            <button className="btn primary small" disabled={busy || !!problem} onClick={run}>
              {busy ? 'Running…' : 'Run query'}
            </button>
            {problem && sql.trim() && <span className="view-error small">{problem}</span>}
            <span className="muted small">At most 500 rows and 10 seconds; nothing is ever written.</span>
          </div>
          {res?.error && <div className="view-error">{res.error}</div>}
          {res && !res.error && res.columns && (
            <>
              <div className="muted small">
                {res.rows?.length ?? 0} row(s){res.truncated ? ` (first ${res.maxRows}; more exist)` : ''} in {res.durationMs} ms
              </div>
              <div style={{ overflowX: 'auto' }}>
                <table className="grid-table" aria-label="query result">
                  <thead>
                    <tr>
                      {res.columns.map((c) => (
                        <th key={c}>{c}</th>
                      ))}
                    </tr>
                  </thead>
                  <tbody>
                    {(res.rows ?? []).map((r, i) => (
                      <tr key={i}>
                        {res.columns!.map((c) => (
                          <td key={c} className="mono">
                            {cell(r[c])}
                          </td>
                        ))}
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </>
          )}
        </div>
      )}
    </div>
  );
}
