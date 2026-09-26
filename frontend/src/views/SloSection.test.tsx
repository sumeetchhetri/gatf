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
import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import SloSection from './SloSection';
import LoadReportView from './LoadReportView';
import { sloOf, type SloVerdict, type LoadReportData } from '../api';

const breach = {
  threshold: 'p95 < 20ms',
  scope: null,
  metric: 'p95',
  op: '<',
  limit: 20,
  limitText: '20ms',
  status: 'FAIL' as const,
  actual: 50,
  actualText: '50ms',
  endpoint: 'orders',
  samples: 1,
  detail: null,
  breach: true,
};
const met = { ...breach, threshold: 'rps >= 10', metric: 'rps', op: '>=', limitText: '10 rps', status: 'PASS' as const, actualText: '401 rps', breach: false };
const unknown = { ...met, threshold: 'login*: p99 < 1s', scope: 'login*', endpoint: null, status: 'NO_DATA' as const, actualText: 'n/a', detail: "no load sample matched 'login*'" };
const slo: SloVerdict = {
  type: 'slo',
  passed: false,
  samples: 1,
  abortedBy: 'p95 < 20ms (orders)',
  onMissing: 'ignore',
  breaches: [breach],
  thresholds: [met, unknown, breach],
};

describe('SloSection (Δ169)', () => {
  it('lists every threshold, breaches first, with the abort reason', () => {
    render(<SloSection slo={slo} />);
    expect(screen.getByText('1 of 3 breached')).toBeTruthy();
    expect(screen.getByText('Aborted early on: p95 < 20ms (orders)')).toBeTruthy();
    const rows = screen.getAllByRole('row').slice(1);
    expect(rows).toHaveLength(3);
    expect(rows[0].textContent).toContain('p95 < 20ms');
    expect(rows[0].textContent).toContain('50ms');
    expect(rows[0].textContent).toContain('BREACH');
    expect(rows[0].className).toBe('st-fail');
    expect(screen.getByText('not evaluated')).toBeTruthy();
    expect(screen.getByText("no load sample matched 'login*'")).toBeTruthy();
    expect(screen.getByText('met')).toBeTruthy();
  });

  it('renders nothing without an slo section, and rejects malformed ones', () => {
    const { container } = render(<SloSection slo={null} />);
    expect(container.innerHTML).toBe('');
    expect(sloOf({ type: 'api-index' })).toBeNull();
    expect(sloOf({ slo: { type: 'slo', thresholds: 'x' } })).toBeNull();
    expect(sloOf(null)).toBeNull();
    expect(sloOf({ slo })).toBe(slo);
  });

  it('shows in the load report when the sidecar has one', () => {
    const data = {
      type: 'load-report',
      suiteStats: { totalSuiteRuns: 1, totalUserSuiteRuns: 1, totalTestCount: 1, failedTestCount: 0, skippedTestCount: 0, executionTime: 1000, totalRuns: 0, failedRuns: 0 },
      slo: { ...slo, passed: true, breaches: [], thresholds: [met], abortedBy: null },
    } as unknown as LoadReportData;
    render(<LoadReportView data={data} baseDir="" onOpenReport={() => {}} />);
    expect(screen.getByText('1 met')).toBeTruthy();
  });
});
