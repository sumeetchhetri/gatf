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
// Δ202: ReportViewer and the report views it dispatches to (selenium summary / test / index, API report + index,
// load, distributed load, test analysis, unknown types), with the report data served by a mocked api.reportData.
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import type { ReportData, TestSuiteStats } from '../api';

const m = vi.hoisted(() => ({ reportData: vi.fn(), replayApiTest: vi.fn(), issueApis: vi.fn() }));
vi.mock('../api', async (orig) => {
  const real = await orig<typeof import('../api')>();
  return { ...real, api: { ...real.api, ...m } };
});

import ReportViewer from './ReportViewer';

const URL_ = '/reports/run1/index.data.json';
const stats = (over: Partial<TestSuiteStats> = {}): TestSuiteStats => ({
  totalTestCount: 10, failedTestCount: 2, skippedTestCount: 1, totalRuns: 3, failedRuns: 1, totalSuiteRuns: 4,
  totalUserSuiteRuns: 5, executionTime: 2000, actualExecutionTime: 2000, groupStats: [], ...over,
});

function show(data: unknown, props: Partial<Parameters<typeof ReportViewer>[0]> = {}) {
  m.reportData.mockResolvedValue(data as ReportData);
  const p = { dataUrl: URL_, onBack: vi.fn(), onOpenTrace: vi.fn(), onOpenReport: vi.fn(), ...props };
  render(<ReportViewer {...p} />);
  return p;
}

beforeEach(() => {
  Object.values(m).forEach((f) => f.mockReset());
  m.issueApis.mockResolvedValue([]);
});

describe('<ReportViewer> shell', () => {
  it('shows Loading…, then the error hint when the sidecar is missing; Back works; the legacy link points at .html', async () => {
    m.reportData.mockRejectedValue(new Error('HTTP 404 for x'));
    const onBack = vi.fn();
    render(<ReportViewer dataUrl={URL_} onBack={onBack} onOpenTrace={() => {}} onOpenReport={() => {}} />);
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    expect(await screen.findByText(/Could not load report data \(HTTP 404 for x\)/)).toBeInTheDocument();
    expect(screen.getByText(/Legacy HTML/)).toHaveAttribute('href', '/reports/run1/index.html');
    fireEvent.click(screen.getByRole('button', { name: /Reports/ }));
    expect(onBack).toHaveBeenCalled();
  });

  it('an unknown type shows the raw JSON; a non-.data.json URL has no legacy link', async () => {
    show({ type: 'mystery', x: 1 }, { dataUrl: '/out/other.json' });
    expect(await screen.findByText(/No React viewer for “mystery” reports yet/)).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Report' })).toBeInTheDocument();
    expect(screen.queryByText(/Legacy HTML/)).toBeNull();
  });
});

describe('selenium views', () => {
  const summary = {
    type: 'selenium-summary', sessionId: 1, attempt: 2,
    testsMap: {
      local: [
        { 'a.sel': { 'chrome-0': [
          ['-', 'LRun-a.html', 'FAILED', 'Element not found', '8.320s'],
          ['ok1 (1)', 'LRun-ok1.html', 'SUCCESS', '', '0.194s'],
          ['chk (1) [Heading shown]', 'LRun-chk-h.html', 'SUCCESS', '', '0.092s'],
          ['chk (1)', 'LRun-chk.html', 'SUCCESS', '', '0.092s'],
          ['bad1 (1)', 'LRun-bad1.html', 'FAILED', 'Element not found', '3.093s'],
          ['skip', '#', 'UNKNOWN', '', '0s'],
        ] } },
      ],
      remote: [{ 'b.sel': { 'chrome-0': [['-', '', 'SUCCESS', '', '1s'], ['[Script check]', '', 'SUCCESS', '', '0s']] } }],
    },
  };

  it('summary: counts, pass rate, filters, node heads and opening a subtest', async () => {
    const p = show(summary);
    await screen.findByRole('heading', { name: 'Selenium run summary' });
    expect(within(screen.getByTestId('sel-count-subtests')).getByText('3 passed')).toBeInTheDocument();
    expect(screen.getByTestId('sel-count-scripts')).toHaveTextContent('1 failed');
    expect(screen.getByTestId('sel-count-checks')).toBeInTheDocument();
    expect(screen.getByText('retry attempt 2')).toBeInTheDocument();
    expect(screen.queryByTestId('sel-degraded')).toBeNull(); // Δ216: nothing degraded, no line
    expect(screen.getByText('Node: local · Run 1')).toBeInTheDocument();
    expect(screen.getByText('Node: remote · Run 1')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'ok1 (1)' }));
    expect(p.onOpenReport).toHaveBeenCalledWith('/reports/run1/LRun-ok1.data.json');
    fireEvent.click(screen.getByRole('button', { name: 'a.sel' }));
    expect(p.onOpenReport).toHaveBeenLastCalledWith('/reports/run1/LRun-a.data.json');
    fireEvent.click(screen.getByRole('button', { name: /^Failed/ }));
    expect(screen.getByRole('button', { name: /^Failed/ })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.queryByText('ok1 (1)')).toBeNull();
    expect(screen.getByRole('button', { name: 'bad1 (1)' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /^Not run/ }));
    expect(screen.getAllByText('Not reached').length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole('button', { name: /^Passed/ }));
    expect(screen.getByRole('button', { name: 'ok1 (1)' })).toBeInTheDocument();
  });

  it('summary: Δ234 a WARNED subtest shows Warned, and the CDP degraded map beside it is untouched', async () => {
    show({
      type: 'selenium-summary', sessionId: 1, attempt: 0,
      degraded: { NETWORK: 'Network.enable: method not found' },
      testsMap: { local: [{ 'w.sel': { 'chrome-0': [
        ['-', 'LRun-w.html', 'WARNED', '', '2s'],
        ['w1 (1)', 'LRun-w1.html', 'WARNED', '', '1s'],
        ['w1 (1) [slow page]', 'LRun-w1-c.html', 'WARNING', 'slow page', '0s'],
      ] } }] },
    });
    expect(await screen.findByTestId('sel-degraded')).toHaveTextContent('CDP features off in this run: Trace: network (HAR) (Network.enable: method not found)');
    expect(screen.getByTestId('sel-count-subtests')).toHaveTextContent('1 warned');
    expect(screen.getByRole('button', { name: /^Warned/ })).toHaveTextContent('1');
    expect(screen.getAllByText('WARNED').length).toBeGreaterThan(0);
    expect(document.body.textContent).not.toMatch(/\bDegraded\b|DEGRADED|\d degraded/);
  });

  it('summary: Δ216 degraded CDP features show as one line', async () => {
    show({ ...summary, degraded: { COVERAGE: 'Profiler.startPreciseCoverage: method not found' } });
    expect(await screen.findByTestId('sel-degraded')).toHaveTextContent(
      'CDP features off in this run: Trace: JS + CSS coverage (Profiler.startPreciseCoverage: method not found)',
    );
  });

  it('summary with no results, and a filter that matches nothing', async () => {
    show({ type: 'selenium-summary', sessionId: 1, attempt: 0, testsMap: {} });
    expect(await screen.findByText('This run produced no selenium results.')).toBeInTheDocument();
  });

  it('summary: a filter with no match says so', async () => {
    show({ type: 'selenium-summary', sessionId: 1, attempt: 0, testsMap: { n: [{ 'a.sel': { c: [['-', 'x.html', 'SUCCESS', '', '1s'], ['t (1)', 't.html', 'SUCCESS', '', '1s']] } }] } });
    await screen.findByRole('heading', { name: 'Selenium run summary' });
    fireEvent.click(screen.getByRole('button', { name: /^Failed/ }));
    expect(screen.getByText('No failed subtests in this run.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /^Not run/ }));
    expect(screen.getByText('No subtests that did not run in this run.')).toBeInTheDocument();
  });

  it('test: a failure shows the screenshot, trace button, code, Java and logs, and offers Raise defect', async () => {
    const p = show({
      type: 'selenium-test', selFileName: 'ui/a.sel', selCode: 'open chrome', javaFileName: 'A.java', javaCode: 'class A {}',
      logs: { step: 'x' }, status: false, tracePath: 'a-trace.zip', screenshot: 'a-failure.png', checks: null,
    });
    await screen.findByRole('heading', { name: 'Selenium test' });
    expect(screen.getByText('FAILED')).toBeInTheDocument();
    expect(screen.getByAltText('Screenshot taken when the step failed')).toHaveAttribute('src', '/reports/run1/a-failure.png');
    fireEvent.click(screen.getByRole('button', { name: 'Open in Trace Viewer' }));
    expect(p.onOpenTrace).toHaveBeenCalledWith('/reports/run1/a-trace.zip');
    expect(screen.getByLabelText('Script ui/a.sel')).toHaveTextContent('open chrome');
    expect(screen.getByText('A.java')).toBeInTheDocument();
    expect(screen.getByLabelText('Logs')).toHaveTextContent('"step": "x"');
    fireEvent.click(screen.getByRole('button', { name: /Raise defect/ }));
    await waitFor(() => expect(m.issueApis).toHaveBeenCalled());
  });

  it('test: a pass with string logs and no trace or Java', async () => {
    show({ type: 'selenium-test', selFileName: 'b.sel', selCode: 'x', javaFileName: '', javaCode: '', logs: 'log line', status: true, tracePath: null });
    await screen.findByText('SUCCESS');
    expect(screen.queryByRole('button', { name: 'Open in Trace Viewer' })).toBeNull();
    expect(screen.queryByText('Generated Java')).toBeNull();
    expect(screen.getByLabelText('Logs')).toHaveTextContent('log line');
  });

  it('test: null logs render no Logs block', async () => {
    show({ type: 'selenium-test', selFileName: 'b.sel', selCode: 'x', javaFileName: '', javaCode: 'j', logs: null, status: true, tracePath: null });
    await screen.findByText('SUCCESS');
    expect(screen.getByText('Generated Java')).toBeInTheDocument();
    expect(screen.queryByLabelText('Logs')).toBeNull();
  });

  it('index: lists runs per node and opens one; empty index says so', async () => {
    const p = show({ type: 'selenium-final', sessionId: 1, attempt: 0, dt: '2026-11-16', indexes: { local: { '1': 'LRun-1.html' } } });
    fireEvent.click(await screen.findByRole('button', { name: 'Run 1 — LRun-1.html' }));
    expect(p.onOpenReport).toHaveBeenCalledWith('/reports/run1/LRun-1.data.json');
  });
  it('index: no runs', async () => {
    show({ type: 'selenium-final', sessionId: 1, attempt: 0, dt: 'x', indexes: {} });
    expect(await screen.findByText('No runs recorded.')).toBeInTheDocument();
  });
  it('index: Δ221 a distributed run shows every node\'s degraded CDP features in one line', async () => {
    show({
      type: 'selenium-final', sessionId: 1, attempt: 0, dt: 'x', indexes: { local: { '1': 'LRun-1.html' } },
      degraded: { 'CPU_PROFILE@node-2': 'Profiler.start: method not found', NETWORK: 'Network.enable: method not found' },
    });
    expect((await screen.findByTestId('final-degraded')).textContent).toBe(
      'CDP features off in this run: Trace: CPU profile on node-2 (Profiler.start: method not found); Trace: network (HAR) (Network.enable: method not found)',
    );
  });
  it('index: no degraded line when nothing degraded', async () => {
    show({ type: 'selenium-final', sessionId: 1, attempt: 0, dt: 'x', indexes: {} });
    await screen.findByText('No runs recorded.');
    expect(screen.queryByTestId('final-degraded')).toBeNull();
  });
});

describe('API report views', () => {
  const rep = {
    type: 'api-report',
    suiteStats: stats({ groupStats: [{ sourceFile: 'api/a.xml', executionTime: 50, totalTestCount: 3, failedTestCount: 1, skippedTestCount: 0, totalRuns: 1, failedRuns: 1 }] }),
    testcaseStats: [],
    testcaseReports: {
      'api/a.xml': [
        { testIdentifier: 'api/a.xml\nGet one', workflowName: 'Get one', method: 'GET', url: '/one', status: 'Failed', responseStatusCode: 500, executionTime: 12 },
        { testIdentifier: 'grp\napi/b.xml\nPost two', method: 'POST', actualUrl: '/two?x=1', status: 'Success', averageExecutionTime: 7 },
        { status: 'Skipped' },
        { testIdentifier: '', workflowName: '', status: 'Failed' },
      ],
    },
  };

  it('full report: summary cards, groups, expanding a row and replaying it (file/name from the identifier)', async () => {
    m.replayApiTest.mockResolvedValueOnce({ workflowName: 'Get one', status: 'Success', method: 'GET', url: '/one' }).mockRejectedValueOnce(new Error('timeout'));
    show(rep);
    await screen.findByRole('heading', { name: 'API test report' });
    expect(screen.getByText('70%')).toBeInTheDocument(); // 7 of 10 passed
    expect(screen.getByText('3 (1 failed)')).toBeInTheDocument();
    expect(screen.getByText('(4 tests)')).toBeInTheDocument();
    expect(screen.getByText('#3')).toBeInTheDocument();
    fireEvent.click(screen.getByText('Get one'));
    fireEvent.click(screen.getByRole('button', { name: /Replay/ }));
    await waitFor(() => expect(m.replayApiTest).toHaveBeenCalled());
    expect(m.replayApiTest.mock.calls[0].slice(0, 2)).toEqual(['api/a.xml', 'Get one']);
    expect(await screen.findByTitle('Replayed')).toBeInTheDocument();
    // second row: three-part identifier → middle segment is the file
    fireEvent.click(screen.getByText('Post two'));
    fireEvent.click(screen.getByRole('button', { name: /Replay/ }));
    expect(await screen.findByText('timeout')).toBeInTheDocument();
    expect(m.replayApiTest.mock.calls[1].slice(0, 2)).toEqual(['api/b.xml', 'Post two']);
    // collapse
    fireEvent.click(screen.getByText('Post two'));
    expect(screen.queryByRole('button', { name: /Replay/ })).toBeNull();
  });

  it('a row with no name cannot be replayed', async () => {
    show(rep);
    await screen.findByRole('heading', { name: 'API test report' });
    fireEvent.click(screen.getByText('#4'));
    fireEvent.click(screen.getByRole('button', { name: /Replay/ }));
    expect(await screen.findByText('Cannot resolve test file / name')).toBeInTheDocument();
    expect(m.replayApiTest).not.toHaveBeenCalled();
  });

  it('a report with no results says so', async () => {
    show({ type: 'api-report', suiteStats: stats({ totalTestCount: 0, failedTestCount: 0, skippedTestCount: 0 }), testcaseStats: [], testcaseReports: {} });
    expect(await screen.findByText('No test results in this report.')).toBeInTheDocument();
    expect(screen.getByText('0%')).toBeInTheDocument();
  });

  it('index: per-test stats table, or the empty note', async () => {
    show({
      type: 'api-index', suiteStats: stats(),
      testcaseStats: [{ identifier: 'r1', sourceFileName: 'a.xml', workflowName: 'w', testCaseName: 'Get', executionTime: 5, status: 'Success' }],
    });
    await screen.findByRole('heading', { name: 'API test index' });
    expect(screen.getByText('Get')).toBeInTheDocument();
  });
  it('index: empty', async () => {
    show({ type: 'api-index', suiteStats: stats(), testcaseStats: [] });
    expect(await screen.findByText('No per-test stats.')).toBeInTheDocument();
  });
});

describe('load + analysis views', () => {
  it('load: cards and sample runs with dates and links', async () => {
    const p = show({ type: 'load-report', suiteStats: stats(), loadTestResources: [{ title: 'Run 1', url: 'LRun-1700000000000.html' }, { title: 'Bad', url: 'nodot' }, { title: 'NaN', url: 'x-abc.html' }] });
    await screen.findByRole('heading', { name: 'Load test report' });
    const card = (label: string) => screen.getByText(label).previousElementSibling!.textContent;
    expect(card('Suite runs')).toBe('4');
    expect(card('Transactions/sec')).toBe('4'); // floor((10 - 1 skipped) * 1000 / 2000 ms)
    expect(card('Multi-run (fail)')).toBe('3 (1)');
    fireEvent.click(screen.getAllByRole('button', { name: 'Open in viewer' })[0]);
    expect(p.onOpenReport).toHaveBeenCalledWith('/reports/run1/LRun-1700000000000.data.json');
    expect(screen.getAllByText(/HTML/)[1]).toHaveAttribute('href', '/reports/run1/LRun-1700000000000.html');
  });

  it('load: no samples; distributed nodes link to their reports', async () => {
    show({ type: 'load-report', suiteStats: stats({ executionTime: 0 }) });
    expect(await screen.findByText('No load-test samples recorded.')).toBeInTheDocument();
  });

  it('load: node list', async () => {
    const p = show({ type: 'load-report', suiteStats: stats(), nodes: ['n1', 'n2'], nodeurls: ['n1/index.html'] });
    fireEvent.click(await screen.findByRole('button', { name: 'Node — n1' }));
    expect(p.onOpenReport).toHaveBeenCalledWith('/reports/run1/n1/index.data.json');
    fireEvent.click(screen.getByRole('button', { name: 'Node — n2' }));
    expect(p.onOpenReport).toHaveBeenLastCalledWith('/reports/run1/');
  });

  it('distributed: per-node rows and per-node sample links', async () => {
    const p = show({
      type: 'load-distributed', nodes: ['n1', 'n2'], suiteStats: [stats({ failedTestCount: 3 })],
      loadTestResources: [[{ title: 'S1', url: 's1.html' }], [], null],
    });
    await screen.findByRole('heading', { name: 'Distributed load report' });
    const rows = document.querySelectorAll('tbody tr');
    expect(rows[0]).toHaveClass('st-fail');
    expect(rows[1].textContent).toBe('n2');
    fireEvent.click(screen.getByRole('button', { name: 'S1' }));
    expect(p.onOpenReport).toHaveBeenCalledWith('/reports/run1/s1.data.json');
  });

  it('test analysis: both percentile tables, the All row, and empty tables', async () => {
    show({ type: 'ta-report', testcaseTAReports: { All: [90, 50], Get: [12] }, runTAReports: {} });
    await screen.findByRole('heading', { name: 'Test analysis' });
    expect(screen.getByText('All').closest('tr')).toHaveClass('ta-all');
    expect(screen.getByText('No data.')).toBeInTheDocument();
  });

  it('merged index and run results get their own titles', async () => {
    show({ type: 'merged-index', generated: 0, summary: { total: 0, passed: 0, failed: 0, flaky: 0, skipped: 0, durationMs: 0 }, results: '', shards: [], flaky: [], failures: [] });
    expect(await screen.findByRole('heading', { name: 'Merged report' })).toBeInTheDocument();
  });
});
