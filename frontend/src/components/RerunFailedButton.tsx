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
import { useEffect, useRef, useState } from 'react';
import { api } from '../api';
import type { ExecStatus, LastFailedMode, LastFailedPreview } from '../api';

/** Δ235: the calls the button makes (injectable for tests). */
export interface RerunDeps {
  load: (mode: LastFailedMode) => Promise<LastFailedPreview>;
  start: (pluginType: string, mode: LastFailedMode, query: string) => Promise<{ ok: boolean; data: ExecStatus }>;
  poll: (pluginType: string) => Promise<{ ok: boolean; data: ExecStatus }>;
}

const DEFAULT_DEPS: RerunDeps = {
  load: (mode) => api.lastFailed(mode),
  start: (pt, mode, query) => api.rerunFailed(pt, mode, query),
  poll: (pt) => api.execPoll(pt),
};

/** The terminal states of an /execute status payload: 'done', 'failed', or null while it still runs. */
export function execOutcome(data: ExecStatus): 'done' | 'failed' | null {
  if (Array.isArray(data.error)) return 'failed';
  const s = String(data.error ?? '');
  if (/completed/i.test(s)) return 'done';
  if (/failed with Error|Unknown Error/i.test(s)) return 'failed';
  return null;
}

/** "Re-run failed (2)", with the tests in the tooltip. */
export function rerunLabel(p: LastFailedPreview | null): string {
  return 'Re-run failed' + (p && p.count > 0 ? ' (' + p.count + ')' : '');
}

/**
 * Δ235: "Re-run failed" for a finished run: runs only the failed tests of the out folder's gatf-results.json, the
 * selection `gatf test --last-failed` makes. Hidden when that report has no failures. With `onStarted` the caller takes
 * over the run (the Execute view polls it); without it the button polls and reports the outcome itself (Reports).
 */
export default function RerunFailedButton({
  refreshKey,
  pluginType,
  query = '',
  disabled,
  onStarted,
  onDone,
  deps = DEFAULT_DEPS,
}: {
  /** Reload the preview when this changes (e.g. a run finished). */
  refreshKey?: unknown;
  /** Force the run type (the Execute view's mode); default: the report's. */
  pluginType?: string;
  /** Extra /execute query, e.g. the Execute view's `&env=…` (none: the server reuses the failed run's profile). */
  query?: string;
  disabled?: boolean;
  onStarted?: (pluginType: string, data: ExecStatus) => void;
  onDone?: (outcome: 'done' | 'failed') => void;
  deps?: RerunDeps;
}) {
  const [preview, setPreview] = useState<LastFailedPreview | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const [running, setRunning] = useState(false);
  const timer = useRef<number | null>(null);

  useEffect(() => {
    let live = true;
    Promise.resolve()
      .then(() => deps.load('failed')) // a server without /api/last-failed (or a mocked api) just hides the button
      .then((p) => live && setPreview(p))
      .catch(() => live && setPreview(null));
    return () => {
      live = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [refreshKey]);
  useEffect(
    () => () => {
      if (timer.current != null) clearInterval(timer.current);
    },
    [],
  );

  // hidden with no failures, and when the caller's run type (the Execute view's mode) is not the report's
  const mismatch = !!pluginType && !!preview?.pluginType && preview.pluginType !== pluginType;
  if (!preview || preview.count <= 0 || preview.error || mismatch) return msg ? <span className="muted small">{msg}</span> : null;
  const pt = pluginType || preview.pluginType || 'executor-sel';

  const finish = (outcome: 'done' | 'failed', text: string) => {
    if (timer.current != null) clearInterval(timer.current);
    timer.current = null;
    setRunning(false);
    setMsg(text);
    onDone?.(outcome);
  };

  const run = () => {
    setRunning(true);
    setMsg('Re-running ' + preview.count + ' failed test' + (preview.count === 1 ? '' : 's') + '…');
    deps
      .start(pt, 'failed', query)
      .then(({ data }) => {
        const now = execOutcome(data);
        if (onStarted) {
          setRunning(false);
          setMsg(null);
          onStarted(pt, data);
          return;
        }
        if (now === 'failed' || /already in progress|scheduled run is in progress/i.test(String(data.error ?? ''))) {
          finish('failed', Array.isArray(data.error) ? 'Re-run failed to start' : String(data.error));
          return;
        }
        timer.current = window.setInterval(() => {
          deps
            .poll(pt)
            .then(({ data: d }) => {
              const o = execOutcome(d);
              if (o === 'done') finish('done', 'Re-run completed — the report now marks the re-run tests.');
              else if (o === 'failed') finish('failed', Array.isArray(d.error) ? 'Re-run failed — see the report.' : String(d.error));
            })
            .catch(() => {
              /* transient: keep polling */
            });
        }, 2000);
      })
      .catch((e: Error) => finish('failed', e.message));
  };

  return (
    <>
      <button
        className="btn small"
        disabled={disabled || running}
        onClick={run}
        title={'Runs only the failed tests of ' + preview.source + ' (gatf test --last-failed):\n' + (preview.tests ?? []).join('\n')}
      >
        {'↻'} {rerunLabel(preview)}
      </button>
      {msg && <span className="muted small">{msg}</span>}
    </>
  );
}
