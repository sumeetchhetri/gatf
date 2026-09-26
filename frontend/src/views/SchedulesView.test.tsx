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
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import type { SchedulesIndex, ScheduleRun } from '../schedule/schedules';
import { fmtDuration, statusTone, triggerLabel } from '../schedule/schedules';

const schedules = vi.fn();
const scheduleHistory = vi.fn();
const scheduleRun = vi.fn();
vi.mock('../api', async (orig) => {
  const real = await orig<typeof import('../api')>();
  return {
    ...real,
    api: {
      ...real.api,
      schedules: (...a: unknown[]) => schedules(...a),
      scheduleHistory: (...a: unknown[]) => scheduleHistory(...a),
      scheduleRun: (...a: unknown[]) => scheduleRun(...a),
    },
  };
});

import SchedulesView from './SchedulesView';

const run = (over: Partial<ScheduleRun> = {}): ScheduleRun => ({
  id: 'r1',
  scheduleId: 'nightly',
  trigger: 'CRON',
  status: 'PASSED',
  firedAt: Date.UTC(2026, 10, 16, 3, 0),
  durationMs: 65_000,
  detail: 'cron 0 3 * * * at 2026-11-16T03:00Z',
  ...over,
});

const index = (over: Partial<SchedulesIndex> = {}): SchedulesIndex => ({
  enabled: true,
  file: 'gatf-schedules.json',
  schedules: [
    {
      id: 'nightly',
      enabled: true,
      cron: '0 3 * * *',
      timezone: 'Asia/Kolkata',
      nextFire: '2026-11-17T03:00+05:30',
      pluginType: 'executor-api',
      files: [],
      overlap: 'SKIP',
      triggers: ['cron', 'webhook'],
      running: false,
      queued: 0,
      lastRun: run(),
    },
  ],
  ...over,
});

describe('schedule formatters', () => {
  it('formats durations', () => {
    expect(fmtDuration(undefined)).toBe('—');
    expect(fmtDuration(250)).toBe('250 ms');
    expect(fmtDuration(2000)).toBe('2 s');
    expect(fmtDuration(1234)).toBe('1.2 s');
    expect(fmtDuration(65_000)).toBe('1 m 5 s');
    expect(fmtDuration(3_723_000)).toBe('1 h 2 m');
  });
  it('maps status and trigger', () => {
    expect(statusTone('PASSED')).toBe('ok');
    expect(statusTone('ERROR')).toBe('bad');
    expect(statusTone('SKIPPED')).toBe('warn');
    expect(statusTone('RUNNING')).toBe('busy');
    expect(triggerLabel('FILE_DROP')).toBe('file drop');
    expect(triggerLabel('MANUAL')).toBe('run now');
  });
});

describe('<SchedulesView>', () => {
  beforeEach(() => {
    schedules.mockReset();
    scheduleHistory.mockReset();
    scheduleRun.mockReset();
  });

  it('lists schedules and the run history, including skipped fires', async () => {
    schedules.mockResolvedValue(index());
    scheduleHistory.mockResolvedValue({
      runs: [
        run({ id: 'r2', trigger: 'WEBHOOK', status: 'SKIPPED', durationMs: null, message: 'overlap: the previous run is still in flight' }),
        run(),
      ],
    });
    render(<SchedulesView onOpenReports={() => {}} />);
    const sched = await screen.findByRole('table', { name: 'Schedules' });
    expect(within(sched).getByText('0 3 * * *')).toBeTruthy();
    expect(within(sched).getByText('2026-11-17T03:00+05:30')).toBeTruthy();
    expect(within(sched).getByText('cron, webhook')).toBeTruthy();
    const hist = screen.getByRole('table', { name: 'Run history' });
    expect(within(hist).getByText('SKIPPED')).toBeTruthy();
    expect(within(hist).getByText(/still in flight/)).toBeTruthy();
    expect(within(hist).getByText('1 m 5 s')).toBeTruthy();
    expect(within(hist).getAllByRole('button', { name: 'Report' })).toHaveLength(1);
  });

  it('Run now posts and reports a skip', async () => {
    schedules.mockResolvedValue(index());
    scheduleHistory.mockResolvedValue({ runs: [] });
    scheduleRun.mockResolvedValue({ run: run({ status: 'SKIPPED', message: 'overlap: busy' }) });
    render(<SchedulesView />);
    fireEvent.click(await screen.findByRole('button', { name: 'Run now' }));
    await waitFor(() => expect(scheduleRun).toHaveBeenCalledWith('nightly'));
    expect((await screen.findByTestId('schedule-note')).textContent).toContain('skipped (overlap: busy)');
  });

  it('clicking a schedule filters the history by it', async () => {
    schedules.mockResolvedValue(index());
    scheduleHistory.mockResolvedValue({ runs: [] });
    render(<SchedulesView />);
    fireEvent.click(await screen.findByRole('button', { name: 'nightly' }));
    await waitFor(() => expect(scheduleHistory).toHaveBeenLastCalledWith(50, 'nightly'));
  });

  it('explains how to turn schedules on, and shows a load error', async () => {
    schedules.mockResolvedValueOnce(index({ enabled: false, schedules: [] }));
    scheduleHistory.mockResolvedValue({ runs: [] });
    const { unmount } = render(<SchedulesView />);
    expect(await screen.findByText('gatf-schedules.json')).toBeTruthy();
    unmount();
    schedules.mockResolvedValueOnce(index({ enabled: false, schedules: [], error: 'gatf-schedules.json: schedule `a`: needs a cron expression' }));
    render(<SchedulesView />);
    expect(await screen.findByText(/Schedules are off: .*needs a cron expression/)).toBeTruthy();
  });
});
