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
import { api, fetchOpenapiDrift, DriftRequestError } from '../api';
import type { ReportArtifact } from '../api';
import { asDriftReport, failingShapes, fmtBases, type DriftReportDto } from '../report/openapiDrift';

// Δ167: OpenAPI drift of one run (GET /api/drift): spec operations no case reached, requests the spec does not
// document, and response shape drift across the run. State can be preset as #/drift?report=<row>&spec=<file>&base=<path>.
function hashState(): { report: string; spec: string; base: string } {
  const h = window.location.hash;
  const q = h.indexOf('?');
  const p = new URLSearchParams(q === -1 ? '' : h.slice(q + 1));
  return { report: p.get('report') ?? '', spec: p.get('spec') ?? '', base: p.get('base') ?? '' };
}

export default function DriftView() {
  const init = hashState();
  const [rows, setRows] = useState<ReportArtifact[]>([]);
  const [report, setReport] = useState(init.report);
  const [spec, setSpec] = useState(init.spec);
  const [base, setBase] = useState(init.base);
  const [specs, setSpecs] = useState<string[]>([]);
  const [data, setData] = useState<DriftReportDto | null>(null);
  const [raw, setRaw] = useState<unknown>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api
      .reports()
      .then((idx) => {
        const rs = (idx.reports ?? []).filter((r) => r.type !== 'Load' && r.type !== 'Merged');
        setRows(rs);
        setReport((cur) => cur || (rs.find((r) => r.type === 'API') ?? rs[0])?.name || '');
      })
      .catch((e: Error) => setError(e.message));
  }, []);

  const compare = (specOverride?: string) => {
    if (!report) return;
    const s = specOverride ?? spec;
    setLoading(true);
    setError(null);
    fetchOpenapiDrift(report, s.trim() || undefined, base.trim() || undefined)
      .then((r) => {
        const d = asDriftReport(r);
        setRaw(r);
        setData(d);
        if (d?.specs) setSpecs(d.specs);
        if (d && !s.trim()) setSpec(d.spec);
        if (!d) setError('the server did not return a drift report this page understands');
      })
      .catch((e: Error) => {
        setData(null);
        setError(e.message);
        if (e instanceof DriftRequestError) setSpecs(e.specs);
      })
      .finally(() => setLoading(false));
  };

  return (
    <div className="view">
      <div className="view-head">
        <h2>OpenAPI drift</h2>
        <div className="view-head-right">
          <select aria-label="Run" value={report} onChange={(e) => setReport(e.target.value)}>
            {rows.length === 0 && <option value="">no runs</option>}
            {rows.map((r) => (
              <option key={r.name} value={r.name}>
                {(r.label ?? r.name) + (r.type ? ' (' + r.type + ')' : '')}
              </option>
            ))}
          </select>
          <input
            aria-label="Spec"
            placeholder="spec (relative to the test dir)"
            value={spec}
            list="drift-specs"
            onChange={(e) => setSpec(e.target.value)}
          />
          <datalist id="drift-specs">
            {specs.map((s) => (
              <option key={s} value={s} />
            ))}
          </datalist>
          <input aria-label="Base path" placeholder="base path (optional)" value={base} onChange={(e) => setBase(e.target.value)} />
          <button className="btn small" disabled={!report || loading} onClick={() => compare()}>
            Compare
          </button>
        </div>
      </div>
      {loading && <div className="view-note">Comparing…</div>}
      {error && (
        <div className="view-error">
          Could not compute drift ({error}).
          {specs.length > 0 && (
            <span>
              {' '}
              Specs named in the test files' contracts:{' '}
              {specs.map((s) => (
                <button key={s} className="btn ghost small mono" onClick={() => { setSpec(s); compare(s); }}>
                  {s}
                </button>
              ))}
            </span>
          )}
        </div>
      )}
      {!loading && !error && !data && <div className="empty-tab">Pick a run and a spec, then Compare.</div>}
      {!loading && data && <DriftBody d={data} raw={raw} />}
    </div>
  );
}

function DriftBody({ d, raw }: { d: DriftReportDto; raw: unknown }) {
  const s = d.summary;
  const shapes = failingShapes(d);
  const tiles: Array<[string, number, string]> = [
    ['Operations', s.operations, ''],
    ['Tested', s.tested, 'st-pass'],
    ['Untested', s.untested, s.untested > 0 ? 'st-fail' : ''],
    ['Undocumented', s.undocumented, s.undocumented > 0 ? 'st-fail' : ''],
    ['Shape drift', s.shapeDrift, s.shapeDrift > 0 ? 'st-warn' : ''],
    ['Requests', s.observations, ''],
  ];
  const href = 'data:application/json;charset=utf-8,' + encodeURIComponent(JSON.stringify(raw, null, 2));
  return (
    <div className="drift">
      <div className="muted small">
        <span className="mono">{d.spec}</span> {d.title && <>· {d.title}</>} · OpenAPI {d.specVersion} · base{' '}
        <span className="mono">{fmtBases(d.bases)}</span> ·{' '}
        <a href={href} download="openapi-drift.json">
          Download JSON
        </a>
      </div>
      <div className="mr-tiles" data-testid="drift-tiles">
        {tiles.map(([label, v, cls]) => (
          <div key={label} className={'mr-tile ' + cls}>
            <div className="mr-tile-v mono">{v}</div>
            <div className="muted small">{label}</div>
          </div>
        ))}
      </div>
      {!d.drift && <div className="view-note">No drift: every operation was exercised, nothing undocumented, every checked response matched.</div>}

      <div className="cov-section">
        <div className="hdr-title">Untested operations</div>
        {d.untested.length === 0 ? (
          <div className="muted small">Every operation was exercised.</div>
        ) : (
          <table className="grid-table" aria-label="Untested operations">
            <thead>
              <tr><th>Operation</th><th>Method</th><th>Path</th></tr>
            </thead>
            <tbody>
              {d.untested.map((o) => (
                <tr key={o.pointer}>
                  <td>{o.operation}</td>
                  <td className="mono">{o.method}</td>
                  <td className="mono">{o.path}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>

      <div className="cov-section">
        <div className="hdr-title">Undocumented endpoints</div>
        {d.undocumented.length === 0 ? (
          <div className="muted small">No request fell outside the spec.</div>
        ) : (
          <table className="grid-table" aria-label="Undocumented endpoints">
            <thead>
              <tr><th>Method</th><th>Path</th><th>Why</th><th>Requests</th><th>Statuses</th><th>Samples</th></tr>
            </thead>
            <tbody>
              {d.undocumented.map((u) => (
                <tr key={u.method + ' ' + u.path}>
                  <td className="mono">{u.method}</td>
                  <td className="mono">{u.path}</td>
                  <td className="small">{u.reason}</td>
                  <td>{u.count}</td>
                  <td className="mono small">{u.statuses.join(', ')}</td>
                  <td className="mono small">
                    {u.samples.map((x) => (
                      <div key={x}>{x}</div>
                    ))}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        {s.undocumentedDropped ? <div className="muted small">+{s.undocumentedDropped} more requests not listed (limit reached).</div> : null}
      </div>

      <div className="cov-section">
        <div className="hdr-title">Response shape drift</div>
        {shapes.length === 0 ? (
          <div className="muted small">Every checked response matched its schema.</div>
        ) : (
          <table className="grid-table" aria-label="Response shape drift">
            <thead>
              <tr><th>Operation</th><th>Failing / checked</th><th>Differences (count)</th></tr>
            </thead>
            <tbody>
              {shapes.map((x) => (
                <tr key={x.pointer}>
                  <td>{x.operation}</td>
                  <td className="mono">
                    {x.failing} / {x.checked}
                  </td>
                  <td className="mono small">
                    {x.failures.map((f) => (
                      <div key={f.message}>
                        {f.message} <span className="muted">×{f.count}</span>
                      </div>
                    ))}
                    {x.moreFailures ? <div className="muted">+{x.moreFailures} more</div> : null}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>

      <details className="cov-section">
        <summary className="small">
          Sources ({d.read.length} read, {d.skipped.length} skipped) · {s.matched} requests matched, {s.outOfScope} outside the spec or not API calls,{' '}
          {s.checked} responses checked
        </summary>
        <ul className="muted small">
          {d.read.map((r) => (
            <li key={'r' + r} className="mono">{r}</li>
          ))}
          {d.skipped.map((r) => (
            <li key={'s' + r} className="mono">skipped {r}</li>
          ))}
        </ul>
      </details>
    </div>
  );
}
