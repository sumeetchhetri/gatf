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
import type { SloVerdict } from '../api';

/** Δ169: the SLO section of a load / API report: every threshold, breaches first. */
export default function SloSection({ slo }: { slo: SloVerdict | null }) {
  if (!slo) return null;
  const rows = [...slo.thresholds].sort((a, b) => Number(b.breach) - Number(a.breach));
  return (
    <section className="view-section" aria-label="SLO thresholds">
      <h3>
        SLO thresholds{' '}
        <span className={'st-badge ' + (slo.passed ? 'st-pass' : 'st-fail')}>
          {slo.passed
            ? `${slo.thresholds.filter((t) => t.status === 'PASS').length} met`
            : `${slo.breaches.length} of ${slo.thresholds.length} breached`}
        </span>
      </h3>
      {slo.abortedBy && <div className="view-note st-fail">Aborted early on: {slo.abortedBy}</div>}
      <table className="grid-table">
        <thead>
          <tr>
            <th>Threshold</th>
            <th className="num">Limit</th>
            <th className="num">Actual</th>
            <th>Case</th>
            <th className="num">Samples</th>
            <th>Status</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((o, i) => (
            <tr key={i} className={o.breach ? 'st-fail' : undefined}>
              <td>
                <code>{o.threshold}</code>
                {o.detail && <div className="muted small">{o.detail}</div>}
              </td>
              <td className="num">
                {o.op} {o.limitText}
              </td>
              <td className="num">{o.actualText}</td>
              <td>{o.endpoint ?? (o.scope ? <code>{o.scope}</code> : 'all cases')}</td>
              <td className="num">{o.samples}</td>
              <td className={o.breach ? 'st-fail' : o.status === 'PASS' ? 'st-pass' : 'muted'}>
                {o.breach ? 'BREACH' : o.status === 'PASS' ? 'met' : 'not evaluated'}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}
