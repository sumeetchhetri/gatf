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
import { api } from '../api';
import type { DataSourceQueryRequest, DataSourceQueryResult } from '../api';
import { selectOnlyProblem } from './DataSourcePanel';

// Δ201: an editor for an API case's database assertions (the Δ185 `dbAssertions` block). The case model's field
// names live in DB_ASSERTION_FIELDS only, so aligning with the merged Δ185 model is a one-line change. A row can be
// tried against the read-only query console before the case is saved.

/** The keys of one assertion in the case model. */
export const DB_ASSERTION_FIELDS = {
  list: 'dbAssertions',
  dataSource: 'dataSource',
  query: 'query',
  rows: 'rows',
  column: 'column',
  equals: 'equals',
  regex: 'regex',
  within: 'within',
  poll: 'poll',
} as const;

export type DbAssertion = Record<string, string | undefined>;

const F = DB_ASSERTION_FIELDS;
const TEXT_FIELDS: Array<[keyof typeof F, string, string]> = [
  ['rows', 'rows', '== 1'],
  ['column', 'column', 'status'],
  ['equals', 'equals', 'PAID'],
  ['regex', 'regex', '^P'],
  ['within', 'within', '5s'],
  ['poll', 'poll', '500ms'],
];

/** Drops empty fields and empty rows (applied on save), so a case without assertions is saved exactly as before. */
export function cleanAssertions(list: DbAssertion[]): DbAssertion[] {
  return list
    .map((a) => {
      const out: DbAssertion = {};
      for (const [k, v] of Object.entries(a)) if (v != null && String(v).trim() !== '') out[k] = String(v);
      return out;
    })
    .filter((a) => Object.keys(a).length > 0);
}

export default function DbAssertionEditor({
  value,
  onChange,
  dataSources,
  query = api.dataSourceQuery,
}: {
  value: unknown;
  onChange: (next: DbAssertion[] | undefined) => void;
  dataSources: string[];
  query?: (req: DataSourceQueryRequest) => Promise<DataSourceQueryResult>;
}) {
  const list: DbAssertion[] = Array.isArray(value) ? (value as DbAssertion[]) : [];
  const [tries, setTries] = useState<Record<number, DataSourceQueryResult | 'busy'>>({});

  const set = (i: number, key: string, v: string) => {
    onChange(list.map((a, j) => (j === i ? { ...a, [key]: v } : a)));
  };
  const add = () => onChange([...list, { [F.dataSource]: dataSources[0] ?? '', [F.query]: '' }]);
  const remove = (i: number) => {
    const next = list.filter((_, j) => j !== i);
    onChange(next.length ? next : undefined);
  };
  const tryIt = (i: number) => {
    const a = list[i];
    const name = a[F.dataSource] ?? '';
    const q = a[F.query] ?? '';
    setTries((t) => ({ ...t, [i]: 'busy' }));
    query({ name, query: q, maxRows: 5, timeoutSec: 10 })
      .then((r) => setTries((t) => ({ ...t, [i]: r })))
      .catch((e) => setTries((t) => ({ ...t, [i]: { error: (e as Error).message } })));
  };

  return (
    <section className="dbae" aria-label="database assertions">
      <div className="tce-bar">
        <strong className="small">Database assertions</strong>
        <span className="muted small">checked after the response, on a read-only connection</span>
        <button className="btn small" onClick={add}>
          + Add DB assertion
        </button>
      </div>
      {list.length === 0 && <div className="view-note muted small">None. Add one to check a row the call should have written.</div>}
      {list.map((a, i) => {
        const t = tries[i];
        const q = a[F.query] ?? '';
        const problem = q.trim() ? selectOnlyProblem(q) : 'Enter a query';
        return (
          <div className="dbae-row" key={i}>
            <div className="cfg-bar">
              <select
                className="sf-input"
                aria-label={`assertion ${i + 1} data source`}
                value={a[F.dataSource] ?? ''}
                onChange={(e) => set(i, F.dataSource, e.target.value)}
              >
                <option value="">—</option>
                {[...new Set([...(a[F.dataSource] ? [a[F.dataSource] as string] : []), ...dataSources])].map((d) => (
                  <option key={d} value={d}>
                    {d}
                  </option>
                ))}
              </select>
              <button className="btn ghost small" disabled={!!problem || t === 'busy'} title={problem ?? ''} onClick={() => tryIt(i)}>
                {t === 'busy' ? 'Trying…' : 'Try query'}
              </button>
              <button className="btn ghost small" onClick={() => remove(i)}>
                Remove
              </button>
            </div>
            <textarea
              className="cfg-raw mono"
              rows={2}
              aria-label={`assertion ${i + 1} query`}
              placeholder="select status from orders where id = :orderId"
              value={q}
              onChange={(e) => set(i, F.query, e.target.value)}
            />
            <div className="cfg-bar">
              {TEXT_FIELDS.map(([k, label, ph]) => (
                <label key={k} className="small muted">
                  {label}{' '}
                  <input
                    className="sf-input"
                    aria-label={`assertion ${i + 1} ${label}`}
                    placeholder={ph}
                    value={a[F[k]] ?? ''}
                    onChange={(e) => set(i, F[k], e.target.value)}
                    style={{ width: 90 }}
                  />
                </label>
              ))}
            </div>
            {t && t !== 'busy' && (
              <div className={'small ' + (t.error ? 'view-error' : 'muted')} role="status">
                {t.error
                  ? t.error
                  : `${t.rows?.length ?? 0} row(s)${t.truncated ? '+' : ''}: ${JSON.stringify(t.rows?.slice(0, 3) ?? [])}`}
              </div>
            )}
          </div>
        );
      })}
    </section>
  );
}
