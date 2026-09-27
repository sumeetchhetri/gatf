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
import DbChecks, { dbCheckState } from './DbChecks';
import ApiResult from './ApiResult';
import type { DbCheck, TestCaseReport } from '../api';

const failed: DbCheck = {
  name: 'order row',
  dataSource: 'shopdb',
  query: 'select status, total from orders where id = :id',
  binds: { id: '1001' },
  expected: ['rows == 1', 'status == NEW'],
  passed: false,
  message: "row 1: status expected == 'NEW', got 'BROKEN'",
  mismatches: ["row 1: status expected == 'NEW', got 'BROKEN'"],
  rowCount: 7,
  columns: ['STATUS', 'TOTAL'],
  rows: [{ STATUS: 'BROKEN', TOTAL: '12.50' }, { STATUS: 'NEW', TOTAL: null }],
  durationMs: 12,
  attempts: 3,
};

describe('DbChecks (Δ185)', () => {
  it('shows the query, binds, expected and the first rows of a failed check', () => {
    render(<DbChecks checks={[failed]} />);
    expect(screen.getByText('Database checks')).toBeInTheDocument();
    expect(screen.getByText('failed')).toBeInTheDocument();
    expect(screen.getByText('select status, total from orders where id = :id')).toBeInTheDocument();
    expect(screen.getByText(/:id = 1001/)).toBeInTheDocument();
    expect(screen.getByText('expected: rows == 1; status == NEW')).toBeInTheDocument();
    expect(screen.getByText("row 1: status expected == 'NEW', got 'BROKEN'")).toBeInTheDocument();
    expect(screen.getByText('BROKEN')).toBeInTheDocument();
    expect(screen.getByText('null')).toBeInTheDocument();
    expect(screen.getByText('3 attempts')).toBeInTheDocument();
    expect(screen.getByText(/5 more row/)).toBeInTheDocument();
  });

  it('renders nothing without checks, and states for pass / skip', () => {
    const { container } = render(<DbChecks checks={[]} />);
    expect(container.innerHTML).toBe('');
    expect(dbCheckState({ dataSource: 'a', passed: true })).toBe('pass');
    expect(dbCheckState({ dataSource: 'a', skipped: true })).toBe('skip');
    expect(dbCheckState({ dataSource: 'a' })).toBe('fail');
  });

  it('is part of the API result view', () => {
    const r = { status: 'Failed', failureReason: 'DbAssertionFailed', error: 'db shopdb: FAILED', dbChecks: [{ ...failed, passed: true, message: undefined }] } as TestCaseReport;
    render(<ApiResult r={r} />);
    expect(screen.getByText('ok')).toBeInTheDocument();
    expect(screen.getByText(/DbAssertionFailed/)).toBeInTheDocument();
  });
});
