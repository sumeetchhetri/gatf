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
import DataSourcePanel, { selectOnlyProblem } from './DataSourcePanel';
import type { DataSourceInfo, DataSourcesIndex } from '../api';

const idx: DataSourcesIndex = {
  profile: 'prod',
  protected: true,
  dataSources: [
    { name: 'shop', kind: 'jdbc', url: 'jdbc:postgresql://db/app?password=****', user: 'app', hasPassword: true, allowWrites: true },
    { name: 'docs', kind: 'mongo', url: 'mongodb://h:27017/shop', allowWrites: false },
    { name: 'odd', kind: 'custom', url: null, allowWrites: false },
  ],
};

describe('Δ201 DataSourcePanel', () => {
  it('accepts a single SELECT and refuses everything else before a round trip', () => {
    expect(selectOnlyProblem('select * from orders')).toBeNull();
    expect(selectOnlyProblem('  WITH x AS (select 1) SELECT * FROM x;')).toBeNull();
    expect(selectOnlyProblem("select 'delete from t' as note")).toBeNull();
    expect(selectOnlyProblem('select 1 -- drop table t')).toBeNull();
    expect(selectOnlyProblem('delete from orders')).toMatch(/SELECT queries only/);
    expect(selectOnlyProblem('select 1; delete from t')).toMatch(/One statement/);
    expect(selectOnlyProblem('select * into t2 from t')).toMatch(/never writes/);
    expect(selectOnlyProblem('select * from t for update')).toMatch(/never writes/);
    expect(selectOnlyProblem('with d as (delete from t returning *) select * from d')).toMatch(/never writes/);
    expect(selectOnlyProblem('   ')).toBe('Enter a query');
  });

  it('lists data sources without a password and shows the protected profile', async () => {
    render(<DataSourcePanel load={() => Promise.resolve(idx)} test={vi.fn()} query={vi.fn()} />);
    await screen.findByLabelText('data sources');
    expect(screen.getByText('jdbc:postgresql://db/app?password=****')).toBeTruthy();
    expect(screen.getByText(/is protected: fixtures never write here/)).toBeTruthy();
    expect(screen.getByText('allowed')).toBeTruthy();
    expect(screen.getAllByText('read-only')).toHaveLength(2);
    expect(document.body.innerHTML).not.toContain('Pw');
  });

  it('tests a connection and shows success and failure', async () => {
    const test = vi
      .fn()
      .mockResolvedValueOnce({ ok: true, message: 'Connected: jdbc shop' })
      .mockResolvedValueOnce({ ok: false, message: 'Connection refused' });
    render(<DataSourcePanel load={() => Promise.resolve(idx)} test={test} query={vi.fn()} />);
    const buttons = await screen.findAllByText('Test connection');
    fireEvent.click(buttons[0]);
    expect(await screen.findByText(/Connected: jdbc shop/)).toBeTruthy();
    fireEvent.click(screen.getAllByText('Test connection')[1]);
    expect(await screen.findByText(/Connection refused/)).toBeTruthy();
    expect(test).toHaveBeenNthCalledWith(1, 'shop');
    expect(test).toHaveBeenNthCalledWith(2, 'docs');
  });

  it('refuses a non-SELECT in the console and runs a SELECT', async () => {
    const query = vi.fn().mockResolvedValue({ columns: ['ID'], rows: [{ ID: 1 }, { ID: null }], truncated: true, maxRows: 2, durationMs: 3 });
    render(<DataSourcePanel load={() => Promise.resolve(idx)} test={vi.fn()} query={query} />);
    const box = await screen.findByLabelText('query');
    fireEvent.change(box, { target: { value: 'delete from orders' } });
    const run = screen.getByText('Run query') as HTMLButtonElement;
    expect(run.disabled).toBe(true);
    expect(screen.getByText(/SELECT queries only/)).toBeTruthy();
    fireEvent.click(run);
    expect(query).not.toHaveBeenCalled();
    fireEvent.change(box, { target: { value: 'select id from orders' } });
    fireEvent.click(screen.getByText('Run query'));
    await waitFor(() => expect(query).toHaveBeenCalledWith({ name: 'shop', query: 'select id from orders', collection: undefined, maxRows: 100, timeoutSec: 10 }));
    expect(await screen.findByLabelText('query result')).toBeTruthy();
    expect(screen.getByText('NULL')).toBeTruthy();
    expect(screen.getByText(/first 2; more exist/)).toBeTruthy();
  });

  it('shows a server refusal and sends the collection for MongoDB', async () => {
    const query = vi.fn().mockResolvedValue({ error: 'The query console runs a single SELECT only', refused: true });
    render(<DataSourcePanel load={() => Promise.resolve(idx)} test={vi.fn()} query={query} />);
    fireEvent.change(await screen.findByLabelText('console data source'), { target: { value: 'docs' } });
    fireEvent.change(screen.getByLabelText('collection'), { target: { value: 'orders' } });
    fireEvent.change(screen.getByLabelText('query'), { target: { value: '{"status": "NEW"}' } });
    fireEvent.click(screen.getByText('Run query'));
    await waitFor(() => expect(query).toHaveBeenCalledWith(expect.objectContaining({ name: 'docs', collection: 'orders' })));
    expect(await screen.findByText(/single SELECT only/)).toBeTruthy();
  });

  it('Δ213 lists a Valkey data source with its kind but keeps it out of the query console', async () => {
    const withStores: DataSourcesIndex = {
      ...idx,
      dataSources: [
        { name: 'cache', kind: 'valkey' as string as DataSourceInfo['kind'], url: null, allowWrites: true },
        { name: 'search', kind: 'opensearch' as string as DataSourceInfo['kind'], url: null, allowWrites: false },
        ...idx.dataSources,
      ],
    };
    render(<DataSourcePanel load={() => Promise.resolve(withStores)} test={vi.fn()} query={vi.fn()} />);
    await screen.findByLabelText('data sources');
    expect(screen.getByText('valkey')).toBeTruthy();
    expect(screen.getByText('opensearch')).toBeTruthy();
    const picker = screen.getByLabelText('console data source') as HTMLSelectElement;
    expect(Array.from(picker.options).map((o) => o.value)).toEqual(['shop', 'docs']);
    expect(picker.value).toBe('shop');
  });

  it('reports a load failure', async () => {
    render(<DataSourcePanel load={() => Promise.reject(new Error('HTTP 401'))} />);
    expect(await screen.findByText(/Could not load the data sources \(HTTP 401\)/)).toBeTruthy();
  });
});
