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
  name: 'name',
  collection: 'collection',
  binds: 'binds',
  rows: 'rows',
  columns: 'columns',
  within: 'within',
  poll: 'poll',
} as const;

/**
 * Δ201a (wave-2 merge): the shape of Δ185's `com.gatf.db.check.DbAssertion`, which the server keeps:
 * `binds` is a map of `:name` marker → value, `columns` a list of `<column> <op> <value>` checks.
 * (Δ201 was built beside Δ185 and wrote `column`/`equals`/`regex`, which the server dropped.)
 */
export type DbAssertion = Record<string, string | string[] | Record<string, string> | number | undefined>;

const F = DB_ASSERTION_FIELDS;
const TEXT_FIELDS: Array<[keyof typeof F, string, string]> = [
  ['name', 'name', 'order row'],
  ['collection', 'collection (Mongo)', 'orders'],
  ['rows', 'rows', '== 1'],
  ['within', 'within', '5s'],
  ['poll', 'poll', '500ms'],
];

const str = (v: unknown): string => (typeof v === 'string' ? v : v == null ? '' : String(v));

/** `columns` (string[]) ⇄ one check per line. */
export function columnsToText(v: unknown): string {
  return Array.isArray(v) ? v.join('\n') : str(v);
}
export function textToColumns(t: string): string[] {
  return t.split('\n').map((l) => l.trim()).filter(Boolean);
}
/** `binds` (map) ⇄ `name=value` lines. */
export function bindsToText(v: unknown): string {
  return v && typeof v === 'object' && !Array.isArray(v)
    ? Object.entries(v as Record<string, string>).map(([k, x]) => `${k}=${x}`).join('\n')
    : '';
}
export function textToBinds(t: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const l of t.split('\n')) {
    const i = l.indexOf('=');
    if (i > 0 && l.slice(0, i).trim()) out[l.slice(0, i).trim()] = l.slice(i + 1).trim();
  }
  return out;
}

/** Drops empty fields and empty rows (applied on save), so a case without assertions is saved exactly as before. */
export function cleanAssertions(list: DbAssertion[]): DbAssertion[] {
  return list
    .map((a) => {
      const out: DbAssertion = {};
      for (const [k, v] of Object.entries(a)) {
        if (v == null) continue;
        if (Array.isArray(v)) { if (v.length) out[k] = v; continue; }
        if (typeof v === 'object') { if (Object.keys(v).length) out[k] = v; continue; }
        if (typeof v === 'number') { out[k] = v; continue; }
        if (String(v).trim() !== '') out[k] = String(v);
      }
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

  const set = (i: number, key: string, v: DbAssertion[string]) => {
    onChange(list.map((a, j) => (j === i ? { ...a, [key]: v } : a)));
  };
  const add = () => onChange([...list, { [F.dataSource]: dataSources[0] ?? '', [F.query]: '' }]);
  const remove = (i: number) => {
    const next = list.filter((_, j) => j !== i);
    onChange(next.length ? next : undefined);
  };
  const tryIt = (i: number) => {
    const a = list[i];
    const name = str(a[F.dataSource]);
    const q = str(a[F.query]);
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
        const q = str(a[F.query]);
        const problem = q.trim() ? selectOnlyProblem(q) : 'Enter a query';
        return (
          <div className="dbae-row" key={i}>
            <div className="cfg-bar">
              <select
                className="sf-input"
                aria-label={`assertion ${i + 1} data source`}
                value={str(a[F.dataSource])}
                onChange={(e) => set(i, F.dataSource, e.target.value)}
              >
                <option value="">—</option>
                {[...new Set([...(a[F.dataSource] ? [str(a[F.dataSource])] : []), ...dataSources])].map((d) => (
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
                    value={str(a[F[k]])}
                    onChange={(e) => set(i, F[k], e.target.value)}
                    style={{ width: 90 }}
                  />
                </label>
              ))}
            </div>
            <label className="small muted">
              column checks, one per line (<span className="mono">status == PAID</span>, <span className="mono">email ~ .*@x\.com</span>)
              <textarea
                className="cfg-raw mono"
                rows={2}
                aria-label={`assertion ${i + 1} columns`}
                placeholder={'status == PAID\ntotal >= 10'}
                value={columnsToText(a[F.columns])}
                onChange={(e) => set(i, F.columns, textToColumns(e.target.value))}
              />
            </label>
            <label className="small muted">
              binds for <span className="mono">:name</span> markers, one <span className="mono">name=value</span> per line ($.path reads the response)
              <textarea
                className="cfg-raw mono"
                rows={2}
                aria-label={`assertion ${i + 1} binds`}
                placeholder={'id=$.id::long'}
                value={bindsToText(a[F.binds])}
                onChange={(e) => set(i, F.binds, textToBinds(e.target.value))}
              />
            </label>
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
