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
// Δ197: types for GET /schedules and GET /schedules/history, plus small pure formatters for the Schedules view.

export type RunStatus = 'QUEUED' | 'RUNNING' | 'PASSED' | 'FAILED' | 'ERROR' | 'SKIPPED';
export type RunTrigger = 'CRON' | 'WEBHOOK' | 'FILE_DROP' | 'GIT_REF' | 'MANUAL';

export interface ScheduleRun {
  id: string;
  scheduleId: string;
  trigger: RunTrigger;
  detail?: string | null;
  status: RunStatus;
  message?: string | null;
  firedAt: number;
  startedAt?: number | null;
  endedAt?: number | null;
  durationMs?: number | null;
  links?: Record<string, string>;
}

export interface ScheduleRow {
  id: string;
  name?: string | null;
  enabled: boolean;
  cron?: string | null;
  timezone: string;
  nextFire?: string | null;
  pluginType: string;
  config?: string | null;
  files: string[];
  overlap: 'SKIP' | 'QUEUE';
  triggers: string[];
  triggerError?: string;
  running: boolean;
  queued: number;
  lastRun?: ScheduleRun | null;
}

export interface SchedulesIndex {
  enabled: boolean;
  file: string;
  error?: string;
  schedules: ScheduleRow[];
}

export interface ScheduleHistory {
  runs: ScheduleRun[];
}

/** 1234 → "1.2 s", 65000 → "1 m 5 s", 3723000 → "1 h 2 m"; missing → "—". */
export function fmtDuration(ms: number | null | undefined): string {
  if (ms == null || !isFinite(ms) || ms < 0) return '—';
  if (ms < 1000) return ms + ' ms';
  if (ms < 60_000) return (ms / 1000).toFixed(1).replace(/\.0$/, '') + ' s';
  const s = Math.floor(ms / 1000);
  if (s < 3600) return Math.floor(s / 60) + ' m ' + (s % 60) + ' s';
  return Math.floor(s / 3600) + ' h ' + Math.floor((s % 3600) / 60) + ' m';
}

/** CSS modifier for a run status badge. */
export function statusTone(s: RunStatus): 'ok' | 'bad' | 'warn' | 'busy' {
  if (s === 'PASSED') return 'ok';
  if (s === 'FAILED' || s === 'ERROR') return 'bad';
  if (s === 'SKIPPED') return 'warn';
  return 'busy';
}

/** What started the run, for people: "cron", "webhook", "file drop", "git ref", "run now". */
export function triggerLabel(t: RunTrigger): string {
  switch (t) {
    case 'CRON':
      return 'cron';
    case 'WEBHOOK':
      return 'webhook';
    case 'FILE_DROP':
      return 'file drop';
    case 'GIT_REF':
      return 'git ref';
    default:
      return 'run now';
  }
}
