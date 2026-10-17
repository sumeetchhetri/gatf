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
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { useState } from 'react';
import DbAssertionEditor, { cleanAssertions, type DbAssertion } from './DbAssertionEditor';

function Host({ initial, query, spy }: { initial?: DbAssertion[]; query?: never; spy: (v: unknown) => void }) {
  const [v, setV] = useState<DbAssertion[] | undefined>(initial);
  return (
    <DbAssertionEditor
      value={v}
      onChange={(n) => {
        setV(n);
        spy(n);
      }}
      dataSources={['shop', 'docs']}
      query={query}
    />
  );
}

describe('Δ201 DbAssertionEditor', () => {
  it('drops empty fields and rows before a save', () => {
    expect(cleanAssertions([{ dataSource: 'shop', query: ' ', rows: '== 1' }, { dataSource: '' }])).toEqual([{ dataSource: 'shop', rows: '== 1' }]);
    expect(cleanAssertions([])).toEqual([]);
    expect(cleanAssertions([{ dataSource: 'shop', columns: [], binds: {} }, { columns: ['n == 0'], showRows: 3 }])).toEqual([{ dataSource: 'shop' }, { columns: ['n == 0'], showRows: 3 }]);
  });

  it('adds, edits and removes an assertion', async () => {
    const spy = vi.fn();
    render(<Host spy={spy} />);
    expect(screen.getByText(/None. Add one/)).toBeTruthy();
    fireEvent.click(screen.getByText('+ Add DB assertion'));
    expect(spy).toHaveBeenLastCalledWith([{ dataSource: 'shop', query: '' }]);
    fireEvent.change(screen.getByLabelText('assertion 1 query'), { target: { value: 'select status from orders where id = :id' } });
    fireEvent.change(screen.getByLabelText('assertion 1 rows'), { target: { value: '== 1' } });
    fireEvent.change(screen.getByLabelText('assertion 1 columns'), { target: { value: 'status == PAID\n\ntotal >= 10' } });
    fireEvent.change(screen.getByLabelText('assertion 1 binds'), { target: { value: 'id=$.id::long\nbad line' } });
    // Δ201a: the shape of Δ185's DbAssertion (columns: string[], binds: map), which the server keeps
    expect(spy).toHaveBeenLastCalledWith([
      { dataSource: 'shop', query: 'select status from orders where id = :id', rows: '== 1', columns: ['status == PAID', 'total >= 10'], binds: { id: '$.id::long' } },
    ]);
    fireEvent.click(screen.getByText('Remove'));
    expect(spy).toHaveBeenLastCalledWith(undefined);
  });

  it('tries a query through the read-only console and refuses a write', async () => {
    const query = vi.fn().mockResolvedValue({ columns: ['STATUS'], rows: [{ STATUS: 'PAID' }] });
    render(
      <DbAssertionEditor
        value={[{ dataSource: 'shop', query: 'update orders set status = 1' }]}
        onChange={() => {}}
        dataSources={['shop']}
        query={query}
      />,
    );
    expect((screen.getByText('Try query') as HTMLButtonElement).disabled).toBe(true);
    render(
      <DbAssertionEditor value={[{ dataSource: 'shop', query: 'select status from orders' }]} onChange={() => {}} dataSources={['shop']} query={query} />,
    );
    const tryButtons = screen.getAllByText('Try query');
    fireEvent.click(tryButtons[1]);
    await waitFor(() => expect(query).toHaveBeenCalledWith({ name: 'shop', query: 'select status from orders', maxRows: 5, timeoutSec: 10 }));
    expect(await screen.findByText(/1 row\(s\): \[\{"STATUS":"PAID"\}\]/)).toBeTruthy();
  });
});
