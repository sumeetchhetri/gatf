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
import type { TraceabilityModel } from '../api';

// Δ190: requirement × test × last result, tests with no requirement, and test × run variant, from `gatf docs`'s
// gatf-traceability.json for the selected config (GET /misc?action=testdocs&format=json).

type Tab = 'requirements' | 'unlinked' | 'runs';

/** Requirements filtered by coverage status ('' = all) and a text query over id / title / module. */
export function filterRequirements(m: TraceabilityModel, status: string, query: string) {
  const q = query.trim().toLowerCase();
  return m.requirements.filter(
    (r) => (!status || r.status === status) && (!q || `${r.id} ${r.title} ${r.module}`.toLowerCase().includes(q)),
  );
}

function Badge({ s }: { s: string }) {
  const tone = /^(Passing|passed)$/.test(s) ? 'ok' : /^(Failing|failed)$/.test(s) ? 'bad' : /^(flaky|Partially run)$/.test(s) ? 'warn' : 'muted';
  return s ? <span className={'badge ' + tone}>{s}</span> : null;
}

export function TraceabilityTables({ model }: { model: TraceabilityModel }) {
  const [tab, setTab] = useState<Tab>('requirements');
  const [status, setStatus] = useState('');
  const [query, setQuery] = useState('');
  const byId = useMemo(() => new Map(model.testCases.map((t) => [t.id, t])), [model]);
  const reqs = filterRequirements(model, status, query);
  const s = model.summary;
  return (
    <div className="trace-matrix">
      <div className="row gap small" role="group" aria-label="Summary">
        <span>
          <b>{s.requirements}</b> requirements
        </span>
        <span>
          <b>{s.covered}</b> covered ({s.coveragePct}%)
        </span>
        <span>
          <b>{s.passing}</b> passing
        </span>
        <span>
          <b>{s.failing}</b> failing
        </span>
        <span>
          <b>{s.testCases}</b> test cases
        </span>
        <span>
          <b>{s.unlinked}</b> with no requirement
        </span>
        {!model.statusApplied && <span className="muted">no run results yet</span>}
      </div>
      <div className="row gap" role="tablist">
        {(['requirements', 'unlinked', 'runs'] as Tab[]).map((t) => (
          <button key={t} role="tab" aria-selected={tab === t} className={'btn small ' + (tab === t ? '' : 'ghost')} onClick={() => setTab(t)}>
            {t === 'requirements' ? 'Requirements' : t === 'unlinked' ? `No requirement (${model.unlinked.length})` : 'By run variant'}
          </button>
        ))}
      </div>
      {tab === 'requirements' && (
        <>
          <div className="row gap">
            <input aria-label="Filter requirements" placeholder="Filter" value={query} onChange={(e) => setQuery(e.target.value)} />
            <select aria-label="Coverage status" value={status} onChange={(e) => setStatus(e.target.value)}>
              <option value="">All statuses</option>
              {['Passing', 'Failing', 'Partially run', 'Not run', 'Not covered'].map((x) => (
                <option key={x}>{x}</option>
              ))}
            </select>
          </div>
          <table className="table">
            <thead>
              <tr>
                <th>Requirement</th>
                <th>Title</th>
                <th>Tests</th>
                <th>Passed</th>
                <th>Failed</th>
                <th>Not run</th>
                <th>Status</th>
              </tr>
            </thead>
            <tbody>
              {reqs.map((r) => (
                <tr key={r.id}>
                  <td className="mono">{r.id}</td>
                  <td>
                    {r.title}
                    {r.note && <span className="muted small"> ({r.note})</span>}
                  </td>
                  <td>
                    {r.tests.map((id) => (
                      <span key={id} className="mono small" title={byId.get(id)?.title}>
                        {id}{' '}
                      </span>
                    ))}
                  </td>
                  <td>{r.passed}</td>
                  <td>{r.failed}</td>
                  <td>{r.notRun}</td>
                  <td>
                    <Badge s={r.status} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {reqs.length === 0 && <p className="muted">No requirement matches.</p>}
        </>
      )}
      {tab === 'unlinked' &&
        (model.unlinked.length === 0 ? (
          <p className="muted">Every test case is linked to a requirement.</p>
        ) : (
          <table className="table">
            <thead>
              <tr>
                <th>Test case</th>
                <th>Title</th>
                <th>Source</th>
                <th>Last status</th>
              </tr>
            </thead>
            <tbody>
              {model.unlinked.map((id) => {
                const t = byId.get(id);
                return (
                  <tr key={id}>
                    <td className="mono">{id}</td>
                    <td>{t?.title}</td>
                    <td className="mono small">{t?.source}</td>
                    <td>
                      <Badge s={t?.status ?? ''} />
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        ))}
      {tab === 'runs' &&
        (model.variants.length === 0 ? (
          <p className="muted">The last run has a single variant (one browser, no data matrix).</p>
        ) : (
          <table className="table">
            <thead>
              <tr>
                <th>Test case</th>
                <th>Title</th>
                {model.variants.map((v) => (
                  <th key={v}>{v}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {model.testCases.map((t) => (
                <tr key={t.id}>
                  <td className="mono">{t.id}</td>
                  <td>{t.title}</td>
                  {model.variants.map((v) => (
                    <td key={v}>
                      <Badge s={t.variants?.[v] ?? ''} />
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        ))}
    </div>
  );
}

export default function TraceabilityView({ onBack }: { onBack: () => void }) {
  const [model, setModel] = useState<TraceabilityModel | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    api
      .traceability()
      .then(setModel)
      .catch((e: Error) => setError(e.message));
  }, []);
  return (
    <div className="view">
      <div className="view-head">
        <h2>Traceability</h2>
        <div className="view-head-right">
          <button className="btn ghost small" onClick={onBack}>
            {'←'} Reports
          </button>
        </div>
      </div>
      {error && <p className="error">Traceability: {error}</p>}
      {!model && !error && <p className="muted">Generating…</p>}
      {model && <TraceabilityTables model={model} />}
    </div>
  );
}
