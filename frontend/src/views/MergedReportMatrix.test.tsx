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
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import MergedReportView, { matrixSize } from './MergedReportView';
import type { MergedIndexData, MatrixRunSummary } from '../api';

// Δ175: the merged index of a `gatf test --matrix` run groups the report by matrix row
const rows = ['dev', 'staging', 'prod'].flatMap((p) =>
  ['chrome', 'firefox'].map((b) => ({ matrixRow: p + '.' + b, label: p + '/' + b, profile: p, browser: b, dir: 'matrix/row-' + p + '.' + b, exitCode: 0 })),
);
const matrix: MatrixRunSummary = { mode: 'cartesian', total: 6, axes: ['profile', 'browser'], rows };
const data: MergedIndexData = {
  type: 'merged-index',
  generated: 0,
  results: 'gatf-results.json',
  summary: { total: 12, passed: 11, failed: 1, flaky: 0, skipped: 0, durationMs: 9000, shard: null, matrix },
  shards: rows.map((r) => ({
    name: r.dir,
    source: '/abs/out/' + r.dir,
    summary: { total: 2, passed: r.matrixRow === 'staging.firefox' ? 1 : 2, failed: r.matrixRow === 'staging.firefox' ? 1 : 0, flaky: 0, skipped: 0, durationMs: 1500, matrixRow: r.matrixRow, matrixLabel: r.label },
    reports: [],
  })),
  flaky: [],
  failures: [{ title: 'ui/shop.sel › [firefox] checkout', error: 'total mismatch', shard: 'matrix/row-staging.firefox' }],
};

describe('MergedReportView (matrix run)', () => {
  beforeEach(() => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('not found', { status: 404 })));
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('lists the six rows of a 3x2 matrix by label, with their own counts', () => {
    render(<MergedReportView data={data} baseDir="/reports/out/" onOpenReport={() => {}} />);
    expect(screen.getByText('Matrix rows')).toBeInTheDocument();
    expect(screen.getByText('6 of 6 matrix row(s), cartesian: profile × browser', { exact: false })).toBeInTheDocument();
    for (const r of rows) expect(screen.getByText(r.label)).toBeInTheDocument();
    const failing = screen.getByText('staging/firefox').closest('tr');
    expect(failing?.className).toContain('st-fail');
    expect(screen.getByText('staging/firefox').getAttribute('title')).toBe('matrix/row-staging.firefox');
    expect(screen.queryByText('Shards')).toBeNull();
  });

  it('a sharded matrix run says how many of the rows it holds', () => {
    render(<MergedReportView data={{ ...data, shards: data.shards.slice(0, 3) }} baseDir="/reports/out/" onOpenReport={() => {}} />);
    expect(screen.getByText('3 of 6 matrix row(s)', { exact: false })).toBeInTheDocument();
  });

  it('a pairwise run names its cartesian size, its seed and its named axes (Δ218)', () => {
    const pw: MatrixRunSummary = {
      mode: 'pairwise',
      total: 9,
      axes: ['profile', 'client'],
      cartesian: 18,
      seed: 1,
      rows: rows.map((r) => ({ ...r, axes: { client: 'web' } })),
    };
    render(<MergedReportView data={{ ...data, summary: { ...data.summary, matrix: pw } }} baseDir="/reports/out/" onOpenReport={() => {}} />);
    expect(screen.getByText('6 of 9 matrix row(s), pairwise: profile × client (cartesian 18, seed 1)', { exact: false })).toBeInTheDocument();
  });

  it('matrixSize is empty for a plain run and lists what the rules dropped', () => {
    expect(matrixSize(matrix)).toBe('');
    expect(matrixSize({ ...matrix, cartesian: 18, excluded: 3 })).toBe(' (cartesian 18, 3 excluded)');
  });
});
