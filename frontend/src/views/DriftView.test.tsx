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

const reports = vi.fn();
const drift = vi.fn();
vi.mock('../api', async (orig) => {
  const real = await orig<typeof import('../api')>();
  return {
    ...real,
    api: { ...real.api, reports: () => reports() },
    fetchOpenapiDrift: (...a: unknown[]) => drift(...a),
  };
});

import DriftView from './DriftView';
import { DriftRequestError } from '../api';

const payload = (over: Record<string, unknown> = {}) => ({
  type: 'openapi-drift',
  version: 1,
  spec: 'petstore-v3.yaml',
  title: 'Swagger Petstore',
  specVersion: '3.0.3',
  bases: ['/api/v3'],
  drift: true,
  summary: { operations: 10, tested: 6, untested: 1, undocumented: 1, shapeDrift: 1, observations: 12, matched: 9, outOfScope: 2, checked: 9, failing: 2 },
  untested: [{ operation: 'deletePet (DELETE /pet/{petId})', method: 'DELETE', path: '/pet/{petId}', pointer: '/paths/~1pet~1{petId}/delete' }],
  undocumented: [
    { method: 'GET', path: '/store/stats', reason: 'path not in the spec', count: 2, statuses: [200], samples: ['https://h/api/v3/store/stats?api_key=[redacted]'], sources: [] },
  ],
  shapes: [
    { operation: 'getPetById (GET /pet/{petId})', method: 'GET', path: '/pet/{petId}', pointer: '/paths/~1pet~1{petId}/get', checked: 4, failing: 2,
      failures: [{ message: "/photoUrls: required property missing (expected 'photoUrls' present)", count: 2 }] },
  ],
  tested: [],
  read: ['run-1/index.data.json (11 cases)'],
  skipped: [],
  specs: ['petstore-v3.yaml'],
  ...over,
});

beforeEach(() => {
  reports.mockReset();
  drift.mockReset();
  window.location.hash = '#/drift';
  reports.mockResolvedValue({
    dir: '/out',
    reports: [
      { name: 'load/index.html', url: '', size: 1, modified: 1, type: 'Load' },
      { name: 'ui/index.html', url: '', size: 1, modified: 2, type: 'Selenium', label: 'ui' },
      { name: 'api/index.html', url: '', size: 1, modified: 3, type: 'API', label: 'api' },
    ],
  });
});

describe('DriftView', () => {
  it('lists untested operations, undocumented endpoints and shape drift for the picked API run', async () => {
    drift.mockResolvedValue(payload());
    render(<DriftView />);
    const run = (await screen.findByLabelText('Run')) as HTMLSelectElement;
    await waitFor(() => expect(run.value).toBe('api/index.html'));
    expect(within(run).queryByText(/load/)).toBeNull(); // load runs have no requests to compare
    fireEvent.click(screen.getByText('Compare'));
    await screen.findByLabelText('Untested operations');
    expect(drift).toHaveBeenCalledWith('api/index.html', undefined, undefined);
    expect(within(screen.getByLabelText('Untested operations')).getByText('deletePet (DELETE /pet/{petId})')).toBeTruthy();
    const un = screen.getByLabelText('Undocumented endpoints');
    expect(within(un).getByText('/store/stats')).toBeTruthy();
    expect(within(un).getByText('https://h/api/v3/store/stats?api_key=[redacted]')).toBeTruthy();
    expect(within(screen.getByLabelText('Response shape drift')).getByText(/photoUrls: required property missing/)).toBeTruthy();
    const tiles = screen.getByTestId('drift-tiles');
    expect(within(tiles).getByText('Untested').parentElement!.className).toContain('st-fail');
    // the spec the server chose is filled in, and the JSON can be downloaded
    expect((screen.getByLabelText('Spec') as HTMLInputElement).value).toBe('petstore-v3.yaml');
    expect(screen.getByText('Download JSON').getAttribute('href')).toMatch(/^data:application\/json/);
  });

  it('passes spec and base from the hash, and shows a clean run', async () => {
    window.location.hash = '#/drift?report=ui%2Findex.html&spec=specs%2Fapi.yaml&base=%2F';
    drift.mockResolvedValue(payload({ drift: false, untested: [], undocumented: [], shapes: [],
      summary: { operations: 2, tested: 2, untested: 0, undocumented: 0, shapeDrift: 0, observations: 3, matched: 3, outOfScope: 0, checked: 3, failing: 0 } }));
    render(<DriftView />);
    await screen.findByLabelText('Run');
    fireEvent.click(screen.getByText('Compare'));
    await screen.findByText(/No drift:/);
    expect(drift).toHaveBeenCalledWith('ui/index.html', 'specs/api.yaml', '/');
    expect(screen.getByText('Every operation was exercised.')).toBeTruthy();
  });

  it('shows the server error and offers the specs the run names', async () => {
    drift.mockRejectedValueOnce(new DriftRequestError('spec is required (the test files name several specs)', ['a.yaml', 'b.yaml']));
    drift.mockResolvedValueOnce(payload({ spec: 'b.yaml' }));
    render(<DriftView />);
    await waitFor(() => expect((screen.getByLabelText('Run') as HTMLSelectElement).value).toBe('api/index.html'));
    fireEvent.click(screen.getByText('Compare'));
    await screen.findByText(/several specs/);
    fireEvent.click(screen.getByText('b.yaml'));
    await screen.findByLabelText('Untested operations');
    expect(drift).toHaveBeenLastCalledWith('api/index.html', 'b.yaml', undefined);
  });

  it('rejects a payload it does not understand', async () => {
    drift.mockResolvedValue({ type: 'api-report' });
    render(<DriftView />);
    await waitFor(() => expect((screen.getByLabelText('Run') as HTMLSelectElement).value).toBe('api/index.html'));
    fireEvent.click(screen.getByText('Compare'));
    await screen.findByText(/does not understand|this page understands/);
  });
});
