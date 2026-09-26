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
import { useCallback, useEffect, useState } from 'react';
import { api } from '../api';
import {
  fmtDuration,
  statusTone,
  triggerLabel,
  type ScheduleRun,
  type SchedulesIndex,
} from '../schedule/schedules';

// Δ197: schedules (cron + triggers) defined in gatf-schedules.json, with Run now and the run history.
// Read-only apart from Run now: schedules are edited in the file (see docs/how-to/schedules-and-triggers.md).
export default function SchedulesView({ onOpenReports }: { onOpenReports?: () => void }) {
  const [index, setIndex] = useState<SchedulesIndex | null>(null);
  const [runs, setRuns] = useState<ScheduleRun[]>([]);
  const [filter, setFilter] = useState<string>('');
  const [err, setErr] = useState<string | null>(null);
  const [note, setNote] = useState<string | null>(null);

  const load = useCallback(() => {
    Promise.all([api.schedules(), api.scheduleHistory(50, filter || undefined)])
      .then(([i, h]) => {
        setIndex(i);
        setRuns(h.runs || []);
        setErr(null);
      })
      .catch((e) => setErr((e as Error).message));
  }, [filter]);

  useEffect(() => {
    load();
    const t = setInterval(load, 5000);
    return () => clearInterval(t);
  }, [load]);

  const runNow = async (id: string) => {
    const d = await api.scheduleRun(id).catch((e) => ({ error: (e as Error).message, run: undefined }));
    if (d.error) setNote('Run now failed: ' + d.error);
    else if (d.run && d.run.status === 'SKIPPED') setNote(id + ': skipped (' + (d.run.message || 'overlap') + ')');
    else setNote(id + ': run queued');
    load();
  };

  return (
    <div className="view">
      <div className="view-head">
        <h2>Schedules</h2>
      </div>
      {err && <div className="view-error">Could not load schedules ({err}).</div>}
      {note && <div className="view-note" data-testid="schedule-note">{note}</div>}
      {index && !index.enabled && (
        <div className="view-note muted">
          {index.error ? (
            <>Schedules are off: {index.error}</>
          ) : (
            <>
              No schedules. Add <code>{index.file}</code> to the server folder to run suites on a cron schedule or from a
              webhook, file drop or git push.
            </>
          )}
        </div>
      )}
      {index && index.enabled && (
        <section className="view-section">
          <div className="tbl-scroll">
            <table className="grid-table" aria-label="Schedules">
              <thead>
                <tr>
                  <th>Schedule</th>
                  <th>Cron</th>
                  <th>Next</th>
                  <th>Triggers</th>
                  <th>Overlap</th>
                  <th>State</th>
                  <th>Last run</th>
                  <th />
                </tr>
              </thead>
              <tbody>
                {index.schedules.map((s) => (
                  <tr key={s.id} data-testid={'schedule-' + s.id}>
                    <td>
                      <button type="button" className="link" onClick={() => setFilter(filter === s.id ? '' : s.id)}>
                        {s.name || s.id}
                      </button>
                      {!s.enabled && <span className="muted small"> (off)</span>}
                    </td>
                    <td>
                      {s.cron ? (
                        <>
                          <code>{s.cron}</code> <span className="muted small">{s.timezone}</span>
                        </>
                      ) : (
                        '—'
                      )}
                    </td>
                    <td>{s.nextFire || '—'}</td>
                    <td>
                      {s.triggers.join(', ') || '—'}
                      {s.triggerError && <div className="view-error small">{s.triggerError}</div>}
                    </td>
                    <td>{s.overlap}</td>
                    <td>{s.running ? 'running' + (s.queued ? ' (+' + s.queued + ' queued)' : '') : s.queued ? 'queued' : 'idle'}</td>
                    <td>
                      {s.lastRun ? (
                        <span className={'badge badge-' + statusTone(s.lastRun.status)}>{s.lastRun.status}</span>
                      ) : (
                        '—'
                      )}
                    </td>
                    <td>
                      <button type="button" disabled={!s.enabled} onClick={() => runNow(s.id)}>
                        Run now
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}
      {index && index.enabled && (
        <section className="view-section">
          <h3 className="small">
            Run history{filter ? ' — ' + filter : ''}{' '}
            {filter && (
              <button type="button" className="link" onClick={() => setFilter('')}>
                show all
              </button>
            )}
          </h3>
          {runs.length === 0 ? (
            <div className="muted small">No runs yet.</div>
          ) : (
            <div className="tbl-scroll">
              <table className="grid-table" aria-label="Run history">
                <thead>
                  <tr>
                    <th>Fired</th>
                    <th>Schedule</th>
                    <th>Trigger</th>
                    <th>Status</th>
                    <th>Duration</th>
                    <th>Detail</th>
                    <th />
                  </tr>
                </thead>
                <tbody>
                  {runs.map((r) => (
                    <tr key={r.id}>
                      <td>{new Date(r.firedAt).toLocaleString()}</td>
                      <td>{r.scheduleId}</td>
                      <td>{triggerLabel(r.trigger)}</td>
                      <td>
                        <span className={'badge badge-' + statusTone(r.status)}>{r.status}</span>
                      </td>
                      <td>{fmtDuration(r.durationMs)}</td>
                      <td>
                        {r.detail}
                        {r.message && <div className="muted small">{r.message}</div>}
                      </td>
                      <td>
                        {(r.status === 'PASSED' || r.status === 'FAILED' || r.status === 'ERROR') && onOpenReports && (
                          <button type="button" className="link" onClick={onOpenReports}>
                            Report
                          </button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>
      )}
    </div>
  );
}
