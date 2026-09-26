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
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import type { TraceabilityModel } from '../api';

const traceability = vi.fn();
vi.mock('../api', async (orig) => {
  const real = await orig<typeof import('../api')>();
  return { ...real, api: { ...real.api, traceability: () => traceability() } };
});

import TraceabilityView, { TraceabilityTables, filterRequirements } from './TraceabilityView';

const model: TraceabilityModel = {
  schema: 'gatf-traceability/1',
  statusApplied: true,
  summary: { requirements: 3, covered: 2, coveragePct: 66.7, passing: 1, failing: 1, testCases: 3, unlinked: 1 },
  testCases: [
    { id: 'TC-AAAA0001', title: 'pay by card', type: 'UI', module: 'ui', source: 'ui/pay.sel', priority: 'P1', status: 'failed', requirements: ['SHOP-1'], tags: [], variants: { chrome: 'passed', firefox: 'failed' } },
    { id: 'TC-AAAA0002', title: 'refund', type: 'API', module: 'api', source: 'api/o.xml', priority: '', status: 'passed', requirements: ['SHOP-2'], tags: [] },
    { id: 'TC-AAAA0003', title: 'history', type: 'API', module: 'api', source: 'api/o.xml', priority: '', status: 'not run', requirements: [], tags: [] },
  ],
  requirements: [
    { id: 'SHOP-1', title: 'Checkout', module: 'Payments', tests: ['TC-AAAA0001'], passed: 0, failed: 1, notRun: 0, status: 'Failing', note: '' },
    { id: 'SHOP-2', title: 'Refund', module: 'SHOP', tests: ['TC-AAAA0002'], passed: 1, failed: 0, notRun: 0, status: 'Passing', note: '' },
    { id: 'SHOP-3', title: 'Wallet', module: 'Wallet', tests: [], passed: 0, failed: 0, notRun: 0, status: 'Not covered', note: '' },
  ],
  unlinked: ['TC-AAAA0003'],
  variants: ['chrome', 'firefox'],
};

describe('TraceabilityView (Δ190)', () => {
  beforeEach(() => traceability.mockReset());

  it('filters requirements by status and text', () => {
    expect(filterRequirements(model, 'Failing', '').map((r) => r.id)).toEqual(['SHOP-1']);
    expect(filterRequirements(model, '', 'wallet').map((r) => r.id)).toEqual(['SHOP-3']);
    expect(filterRequirements(model, '', '').length).toBe(3);
  });

  it('shows the matrix, the unlinked tests and the run variants', () => {
    render(<TraceabilityTables model={model} />);
    expect(screen.getByText('SHOP-3')).toBeTruthy();
    expect(screen.getAllByText('Not covered').some((e) => e.classList.contains('badge'))).toBe(true);
    fireEvent.change(screen.getByLabelText('Coverage status'), { target: { value: 'Passing' } });
    expect(screen.queryByText('SHOP-1')).toBeNull();
    fireEvent.click(screen.getByRole('tab', { name: 'No requirement (1)' }));
    expect(screen.getByText('history')).toBeTruthy();
    fireEvent.click(screen.getByRole('tab', { name: 'By run variant' }));
    expect(screen.getByRole('columnheader', { name: 'firefox' })).toBeTruthy();
    expect(screen.getAllByText('failed').length).toBeGreaterThan(0);
  });

  it('loads from the server and reports errors', async () => {
    traceability.mockResolvedValueOnce(model);
    const { unmount } = render(<TraceabilityView onBack={() => {}} />);
    await waitFor(() => expect(screen.getByText('SHOP-1')).toBeTruthy());
    unmount();
    traceability.mockRejectedValueOnce(new Error('HTTP 400'));
    render(<TraceabilityView onBack={() => {}} />);
    await waitFor(() => expect(screen.getByText('Traceability: HTTP 400')).toBeTruthy());
  });
});
