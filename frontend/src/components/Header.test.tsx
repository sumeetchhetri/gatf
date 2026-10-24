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
import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { Header } from './Header';
import type { Trace } from '../trace/types';

const trace = (extra: Record<string, unknown>) =>
  ({
    meta: { runId: 'LRun-1', selFile: 'a.sel', browser: 'MicrosoftEdge', protocol: 'cdp', startTs: 0, endTs: 10,
      recNetwork: true, recConsole: false, recSnapshots: false, recMetrics: false, recCpu: true, recCoverage: true, recVideo: false,
      truncatedBodies: 0, bytesCaptured: 0, ...extra },
    t0: 0,
    t1: 10,
  }) as unknown as Trace;

describe('Trace Viewer header: degraded CDP features (Δ216)', () => {
  it('shows one line naming each degraded feature and why', () => {
    render(<Header trace={trace({ degraded: { CPU_PROFILE: 'Profiler.start: method not found' } })} onClose={() => {}} />);
    expect(screen.getByTestId('trace-degraded')).toHaveTextContent(
      'CDP features off in this run: Trace: CPU profile (Profiler.start: method not found)',
    );
  });

  it('shows nothing for a trace without degraded features (older traces too)', () => {
    render(<Header trace={trace({})} onClose={() => {}} />);
    expect(screen.queryByTestId('trace-degraded')).toBeNull();
  });
});
