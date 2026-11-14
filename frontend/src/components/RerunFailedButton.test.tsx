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
import { describe, it, expect, vi, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import RerunFailedButton, { execOutcome, rerunLabel, type RerunDeps } from './RerunFailedButton';
import type { LastFailedPreview } from '../api';

const two: LastFailedPreview = {
  source: '/p/out/gatf-results.json',
  mode: 'failed',
  count: 2,
  tests: ['shop.xml › orders', 'shop.xml › cart'],
  apiFiles: ['shop.xml'],
  scripts: [],
  pluginType: 'executor-api',
};

function deps(preview: LastFailedPreview, polls: string[] = ['Execution completed, check Reports Section']): RerunDeps & {
  start: ReturnType<typeof vi.fn>;
  poll: ReturnType<typeof vi.fn>;
} {
  const queue = [...polls];
  return {
    load: vi.fn(() => Promise.resolve(preview)),
    start: vi.fn(() => Promise.resolve({ ok: true, data: { error: 'Execution Started' } })),
    poll: vi.fn(() => Promise.resolve({ ok: true, data: { error: queue.length > 1 ? queue.shift()! : queue[0] } })),
  };
}

afterEach(() => {
  vi.useRealTimers();
});

describe('Δ235 RerunFailedButton', () => {
  it('reads an /execute payload as done, failed or still running', () => {
    expect(execOutcome({ error: 'Execution completed, check Reports Section' })).toBe('done');
    expect(execOutcome({ error: 'Execution failed with Error - no failed tests in /p/out/gatf-results.json' })).toBe('failed');
    expect(execOutcome({ error: ['x', 3, 'a.sel', 'boom'] })).toBe('failed');
    expect(execOutcome({ error: 'Execution already in progress..' })).toBeNull();
    expect(execOutcome({ error: 'Execution Started' })).toBeNull();
    expect(rerunLabel(two)).toBe('Re-run failed (2)');
    expect(rerunLabel(null)).toBe('Re-run failed');
  });

  it('is hidden when the report has no failures or cannot be read', async () => {
    const d = deps({ source: 's', count: 0 });
    const { container } = render(<RerunFailedButton deps={d} />);
    await waitFor(() => expect(d.load).toHaveBeenCalledWith('failed'));
    expect(container.innerHTML).toBe('');
    const e = deps({ source: 's', count: 0, error: 'no report at s' });
    const r2 = render(<RerunFailedButton deps={e} />);
    await waitFor(() => expect(e.load).toHaveBeenCalled());
    expect(r2.container.innerHTML).toBe('');
  });

  it('starts the same selection as --last-failed and polls it to the end', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const d = deps(two, ['Execution already in progress..', 'Execution completed, check Reports Section']);
    const onDone = vi.fn();
    render(<RerunFailedButton deps={d} onDone={onDone} />);
    const b = await screen.findByRole('button', { name: /Re-run failed \(2\)/ });
    expect(b.getAttribute('title')).toContain('shop.xml › orders');
    fireEvent.click(b);
    await waitFor(() => expect(d.start).toHaveBeenCalledWith('executor-api', 'failed', ''));
    expect(screen.getByText('Re-running 2 failed tests…')).toBeTruthy();
    await act(async () => {
      vi.advanceTimersByTime(2100);
    });
    await act(async () => {
      vi.advanceTimersByTime(2100);
    });
    await waitFor(() => expect(onDone).toHaveBeenCalledWith('done'));
    expect(d.poll).toHaveBeenCalledWith('executor-api');
    expect(screen.getByText(/Re-run completed/)).toBeTruthy();
  });

  it('hands the run to the Execute view when it polls itself, with the forced run type', async () => {
    const d = deps(two);
    const onStarted = vi.fn();
    render(<RerunFailedButton deps={d} pluginType="executor-api" query="&env=staging" onStarted={onStarted} />);
    fireEvent.click(await screen.findByRole('button', { name: /Re-run failed/ }));
    await waitFor(() => expect(onStarted).toHaveBeenCalledWith('executor-api', { error: 'Execution Started' }));
    expect(d.start).toHaveBeenCalledWith('executor-api', 'failed', '&env=staging');
    expect(d.poll).not.toHaveBeenCalled();
  });

  it('stays hidden in the Execute view when the report is from the other run type', async () => {
    const d = deps(two);
    const { container } = render(<RerunFailedButton deps={d} pluginType="executor-sel" />);
    await waitFor(() => expect(d.load).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 10));
    expect(container.innerHTML).toBe('');
  });

  it('shows why a re-run could not start', async () => {
    const d = deps(two);
    d.start.mockImplementation(() => Promise.resolve({ ok: false, data: { error: 'A scheduled run is in progress, start this run when it ends' } }));
    const onDone = vi.fn();
    render(<RerunFailedButton deps={d} onDone={onDone} />);
    fireEvent.click(await screen.findByRole('button', { name: /Re-run failed/ }));
    await waitFor(() => expect(onDone).toHaveBeenCalledWith('failed'));
    expect(screen.getByText(/scheduled run is in progress/)).toBeTruthy();
    expect(d.poll).not.toHaveBeenCalled();
  });
});
