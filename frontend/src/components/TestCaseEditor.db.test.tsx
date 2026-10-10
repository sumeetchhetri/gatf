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

const m = vi.hoisted(() => ({
  misc: vi.fn(),
  addCase: vi.fn(),
  updateCase: vi.fn(),
  deleteCase: vi.fn(),
  playApiTest: vi.fn(),
  dataSourceQuery: vi.fn(),
}));
vi.mock('../api', async (orig) => {
  const real = await orig<typeof import('../api')>();
  return { ...real, api: { ...real.api, ...m } };
});

import TestCaseEditor from './TestCaseEditor';

describe('Δ201 <TestCaseEditor> DB assertions', () => {
  beforeEach(() => {
    m.misc.mockResolvedValue({ datasources: ['shop'] });
    m.updateCase.mockResolvedValue('ok');
  });

  it('sends cleaned assertions, nothing for a case without them, and warns when the server drops them', async () => {
    const onReload = vi.fn();
    const cases = [{ name: 'Pay', method: 'POST', url: '/pay' }];
    const { rerender } = render(<TestCaseEditor filePath="api/a.xml" cases={cases} onReload={onReload} />);
    // a case saved without assertions carries no dbAssertions key
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save case' }));
    await waitFor(() => expect(m.updateCase).toHaveBeenCalledTimes(1));
    expect(m.updateCase.mock.calls[0][2]).not.toHaveProperty('dbAssertions');

    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    await screen.findByText('+ Add DB assertion');
    fireEvent.click(screen.getByText('+ Add DB assertion'));
    fireEvent.click(screen.getByText('+ Add DB assertion'));   // an empty second row is dropped on save
    fireEvent.change(screen.getByLabelText('assertion 1 data source'), { target: { value: 'shop' } });
    fireEvent.change(screen.getByLabelText('assertion 1 query'), { target: { value: 'select status from orders' } });
    fireEvent.change(screen.getByLabelText('assertion 1 rows'), { target: { value: '== 1' } });
    fireEvent.change(screen.getByLabelText('assertion 2 data source'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save case' }));
    await waitFor(() => expect(m.updateCase).toHaveBeenCalledTimes(2));
    expect(m.updateCase.mock.calls[1][2].dbAssertions).toEqual([{ dataSource: 'shop', query: 'select status from orders', rows: '== 1' }]);

    // the reloaded case has no dbAssertions: the server dropped them, so say so
    rerender(<TestCaseEditor filePath="api/a.xml" cases={[{ name: 'Pay', method: 'POST', url: '/pay' }]} onReload={onReload} />);
    expect(await screen.findByRole('alert')).toHaveTextContent('did not keep the database assertions of Pay');
  });

  it('no warning when the server keeps them', async () => {
    const cases = [{ name: 'Pay', url: '/pay', dbAssertions: [{ dataSource: 'shop', query: 'select 1' }] }];
    const { rerender } = render(<TestCaseEditor filePath="api/a.xml" cases={cases} onReload={() => {}} />);
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    expect(await screen.findByLabelText('assertion 1 query')).toHaveValue('select 1');
    fireEvent.click(screen.getByRole('button', { name: 'Save case' }));
    await waitFor(() => expect(m.updateCase).toHaveBeenCalled());
    rerender(<TestCaseEditor filePath="api/a.xml" cases={[...cases]} onReload={() => {}} />);
    await waitFor(() => expect(screen.getByText('1 API test case(s)')).toBeInTheDocument());
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
