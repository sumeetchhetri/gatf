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
// Δ244a: the testers' console bugs of 2026-12-08/09. Every test here fails on the base:
//  A1 search "n of m", A2 the search panel in dark mode (tokens; contrast is measured in e2e), B1 one set of report
//  links, B2 the summary line, B3 no full script in the run report, C1 click (not hover) to widen the file list,
//  D1 the failure line opens the failing line, D2 the error's type.
// Layout and theme are also checked in a real browser: e2e/tests/app-bugfixes-244.spec.ts.
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { render, screen, fireEvent, waitFor, act, within } from '@testing-library/react';
import { EditorState } from '@codemirror/state';
import { EditorView } from '@codemirror/view';
import { SearchQuery, findNext, openSearchPanel, setSearchQuery } from '@codemirror/search';
import type { RunPaused, SeleniumSummaryData } from './api';

const m = vi.hoisted(() => ({
  readSel: vi.fn(),
  saveSel: vi.fn(),
  testcaseFiles: vi.fn(),
  playTest: vi.fn(),
  pausedLine: vi.fn(),
  pauseEl: vi.fn(),
  restartSubtest: vi.fn(),
  stopRun: vi.fn(),
  reportData: vi.fn(),
  issueApis: vi.fn(),
}));
vi.mock('./api', async (orig) => {
  const real = await orig<typeof import('./api')>();
  return { ...real, api: { ...real.api, ...m } };
});
vi.mock('./components/LivePane', () => ({ default: () => <div data-testid="live" /> }));

import SelCodeMirror, { FLASH_MS } from './components/SelCodeMirror';
import SelRunner from './components/SelRunner';
import ReportViewer from './views/ReportViewer';
import TestFilesView from './views/TestFilesView';
import { countMatches, searchCountText, SEARCH_COUNT_CAP } from './editor/searchCount';
import { countsFor, errorText, excerpt, loadRunCounts, runErrorOf } from './report/runSummary';
import { loadListWide } from './views/testFilesState';

const realFetch = globalThis.fetch;
beforeEach(() => {
  Object.values(m).forEach((f) => f.mockReset());
  m.issueApis.mockResolvedValue([]);
  m.stopRun.mockResolvedValue({});
  m.pausedLine.mockResolvedValue({} as RunPaused);
  Element.prototype.scrollIntoView = vi.fn();
  globalThis.fetch = vi.fn(async () => new Response('{}', { status: 404 })) as unknown as typeof fetch;
  try { localStorage.clear(); } catch { /* none */ }
});
afterEach(() => {
  globalThis.fetch = realFetch;
  vi.useRealTimers();
  window.location.hash = '';
});

const css = readFileSync(resolve(process.cwd(), 'src/styles.css'), 'utf8');
/** the declarations of every rule whose selector list names `sel` */
const rulesFor = (sel: string) =>
  [...css.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)]
    .filter(([, s]) => s.split(',').map((x) => x.trim().replace(/\s+/g, ' ')).includes(sel))
    .map(([, , body]) => body)
    .join(';');

// ---------------------------------------------------------------------------------------------------------------
describe('A1: the search shows how many matches there are', () => {
  const st = (doc: string, anchor = 0, head = anchor) => EditorState.create({ doc, selection: { anchor, head } });
  const q = (search: string, o: Partial<{ caseSensitive: boolean; regexp: boolean; wholeWord: boolean }> = {}) => new SearchQuery({ search, ...o });

  it('counts over the whole document; n is the selected match, else the next one after the cursor', () => {
    const doc = 'login\nLogin x\n@call "Login"\nlogins';
    expect(countMatches(st(doc), q('login'))).toEqual({ current: 1, total: 4, capped: false });
    expect(countMatches(st(doc, 6, 11), q('login'))).toEqual({ current: 2, total: 4, capped: false }); // selected
    expect(countMatches(st(doc, 7), q('login'))).toEqual({ current: 3, total: 4, capped: false }); // next after
    expect(countMatches(st(doc, doc.length), q('login'))).toEqual({ current: 1, total: 4, capped: false }); // wraps
    // the options change the count
    expect(countMatches(st(doc), q('login', { caseSensitive: true })).total).toBe(2);
    expect(countMatches(st(doc), q('login', { wholeWord: true })).total).toBe(3);
    expect(countMatches(st(doc), q('L.gin', { regexp: true })).total).toBe(4);
  });
  it('0 of 0 for no match, an empty query and an invalid regexp', () => {
    expect(searchCountText(countMatches(st('abc'), q('zzz')))).toBe('0 of 0');
    expect(searchCountText(countMatches(st('abc'), q('')))).toBe('0 of 0');
    expect(searchCountText(countMatches(st('a(c'), q('(', { regexp: true })))).toBe('0 of 0');
  });
  it('a regexp\'s empty matches count, as next selects them (verifier round)', () => {
    expect(countMatches(st('ab\ncd\nef'), q('^', { regexp: true })).total).toBe(3);
  });
  it('stops at 9,999 and shows 9999+', () => {
    const doc = 'a'.repeat(SEARCH_COUNT_CAP + 500);
    const t0 = performance.now();
    const c = countMatches(st(doc), q('a'));
    expect(performance.now() - t0).toBeLessThan(2000);
    expect(c).toEqual({ current: 1, total: SEARCH_COUNT_CAP, capped: true });
    expect(searchCountText(c)).toBe('1 of 9999+');
    expect(searchCountText(countMatches(st(doc, doc.length - 1), q('a')))).toBe('– of 9999+'); // past the cap
    expect(searchCountText(countMatches(st('aaa'), q('a'), 3))).toBe('1 of 3'); // exactly the cap is not "+"
  });
  it('the panel shows n of m beside the find field, live on typing, next and the options', async () => {
    const doc = Array.from({ length: 3000 }, (_, i) => (i % 1000 === 7 ? '@call "Login"' : 'click id@f' + i)).join('\n');
    const { container } = render(<SelCodeMirror value={doc} filePath="big.sel" />);
    const view = EditorView.findFromDOM(container.querySelector('.cm-content') as HTMLElement)!;
    act(() => { openSearchPanel(view); });
    const count = await waitFor(() => {
      const el = container.querySelector('.cm-search-count') as HTMLElement;
      expect(el).toBeTruthy();
      return el;
    });
    // right after the find field
    expect((container.querySelector('.cm-search input[name=search]') as HTMLElement).nextElementSibling).toBe(count);
    expect(count.textContent).toBe('0 of 0');
    expect(count.classList.contains('cm-search-count-none')).toBe(true);
    act(() => { view.dispatch({ effects: setSearchQuery.of(new SearchQuery({ search: 'login' })) }); });
    expect(count.textContent).toBe('1 of 3'); // lines 8, 1008, 2008: outside the rendered viewport too
    expect(count.classList.contains('cm-search-count-none')).toBe(false);
    act(() => { findNext(view); });
    expect(count.textContent).toBe('1 of 3');
    act(() => { findNext(view); });
    expect(count.textContent).toBe('2 of 3');
    act(() => { view.dispatch({ effects: setSearchQuery.of(new SearchQuery({ search: 'login', caseSensitive: true })) }); });
    expect(count.textContent).toBe('0 of 0');
    // typing in the field (the panel commits on keyup)
    const field = container.querySelector('.cm-search input[name=search]') as HTMLInputElement;
    act(() => {
      field.value = 'Login';
      field.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true }));
    });
    expect(count.textContent).toMatch(/^\d of 3$/);
  });
});

// ---------------------------------------------------------------------------------------------------------------
describe('A2: the search panel uses the theme tokens', () => {
  it('buttons, fields, labels and the count take their colours from the theme, not the CodeMirror light palette', () => {
    const btn = rulesFor('.scm .cm-panel.cm-search .cm-button');
    expect(btn).toMatch(/color\s*:\s*var\(--text\)/);
    expect(btn).toMatch(/background-image\s*:\s*none/);
    expect(btn).toMatch(/background\s*:\s*var\(--panel2\)/);
    const field = rulesFor('.scm .cm-panel.cm-search .cm-textfield');
    expect(field).toMatch(/color\s*:\s*var\(--text\)/);
    expect(field).toMatch(/background\s*:\s*var\(--bg\)/);
    expect(rulesFor('.scm .cm-panel.cm-search label')).toMatch(/color\s*:\s*var\(--fg\)/);
    expect(rulesFor('.scm .cm-search-count.cm-search-count-none')).toMatch(/color\s*:\s*var\(--red\)/);
  });
});

// ---------------------------------------------------------------------------------------------------------------
const MAIN = 'open chrome\ngoto http://x\ntype "u" id@user\ntype "p" id@pass\nclick id@go\nclick id@a\nclick id@b\nclick id@c\nclick id@d\nclose';
const selTest = (extra: Record<string, unknown> = {}) => ({
  type: 'selenium-test', selFileName: 'ui/Main.sel', selCode: MAIN + '\n// FULL-SCRIPT-MARKER', javaFileName: 'X.java', javaCode: 'class X{}',
  logs: '', status: true, tracePath: null, ...extra,
});
const summary = (script = 'ui\\Main.sel'): SeleniumSummaryData => ({
  type: 'selenium-summary', sessionId: 1, attempt: 0,
  testsMap: { local: [{ [script]: { 'chrome-0': [
    ['-', 'a.html', 'FAILED', 'x', '12.5s'],
    ['login (1)', 'b.html', 'SUCCESS', '', '2.0s'],
    ['login (1) [shown]', 'c.html', 'SUCCESS', '', '0.1s'],
    ['pay (1)', 'd.html', 'FAILED', 'empty String', '3.0s'],
    ['warny (1)', 'e.html', 'WARNED', '', '1.0s'],
    ['later (1)', 'f.html', 'UNKNOWN', '', ''],
  ] } }, { 'other.sel': { 'chrome-0': [['-', 'z.html', 'SUCCESS', '', '99s'], ['o (1)', 'y.html', 'SUCCESS', '', '1s']] } }] },
});
const final = { type: 'selenium-final', sessionId: 1, attempt: 0, dt: '', indexes: { local: { '1': 'R-1-selenium-index.html' } } };
const reports = (test = selTest()) => (url: string) => {
  if (url === '/reports/run7/selenium-index.data.json') return Promise.resolve(final);
  if (url === '/reports/run7/R-1-selenium-index.data.json') return Promise.resolve(summary());
  if (url === '/reports/run7/ui_Main.data.json') return Promise.resolve(test);
  return Promise.reject(new Error('404 ' + url));
};
const REP = { report: '/reports/run7/ui_Main.html', reportIndex: '/reports/run7/selenium-index.html' };

describe('B1: one set of report links', () => {
  it('the runner bar keeps "Open in new tab" and "Open Reports"; the overlay keeps only its ×', async () => {
    m.playTest.mockResolvedValue(REP);
    m.reportData.mockImplementation(reports());
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    const overlay = await screen.findByTestId('run-report');
    expect(screen.getAllByText('Open in new tab ↗')).toHaveLength(1);
    expect(screen.getAllByText('Open Reports →')).toHaveLength(1);
    expect(within(overlay).queryByText('Open in new tab ↗')).toBeNull();
    expect(within(overlay).queryByText('Open Reports →')).toBeNull();
    expect(within(overlay).getByLabelText('Hide the report')).toBeInTheDocument();
    expect(screen.getByText('Open in new tab ↗')).toHaveAttribute('href', '/reports/run7/ui_Main.html');
  });
});

describe('B2: a summary line on the run report', () => {
  it('counts: this script\'s subtests from the run\'s summary page (checkpoints are not subtests)', () => {
    expect(countsFor(summary(), 'ui/Main.sel')).toEqual({ passed: 1, failed: 1, warned: 1, skipped: 1, seconds: 12.5 });
    // another spelling of the script, or no match at all: every script's
    expect(countsFor(summary('C:\\gatf\\ui\\Main.sel'), 'ui/Main.sel')!.passed).toBe(1);
    expect(countsFor(summary(), 'nope.sel')!.passed).toBe(2);
  });
  it('loadRunCounts follows reportIndex (selenium-final) to its summary pages; null on an older server', async () => {
    const f = vi.fn(reports());
    expect(await loadRunCounts('/reports/run7/selenium-index.html', 'ui/Main.sel', f)).toEqual({ passed: 1, failed: 1, warned: 1, skipped: 1, seconds: 12.5 });
    expect(f).toHaveBeenCalledWith('/reports/run7/R-1-selenium-index.data.json');
    expect(await loadRunCounts(undefined, 'ui/Main.sel', f)).toBeNull();
    expect(await loadRunCounts('/reports/x/selenium-index.html', 'ui/Main.sel', f)).toBeNull();
  });
  it('a failed run: status, counts and time, then the failing file:line (a link) with its error', async () => {
    const onOpenLine = vi.fn();
    m.playTest.mockResolvedValue({ ...REP, error: ['pay', 6, 'ui\\Main.sel', 'empty String'] });
    m.reportData.mockImplementation(reports(selTest({ status: false })));
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} onOpenLine={onOpenLine} />);
    const sum = await screen.findByTestId('run-summary');
    expect(within(sum).getByTestId('run-summary-status')).toHaveTextContent('FAILED');
    const counts = await within(sum).findByTestId('run-summary-counts');
    expect(counts).toHaveTextContent('1 passed1 failed1 warned1 skipped12.5s');
    const fail = within(sum).getByTestId('run-summary-fail');
    expect(fail).toHaveTextContent('ui/Main.sel:6');
    expect(fail).toHaveTextContent('empty String');
    fireEvent.click(within(fail).getByText('ui/Main.sel:6'));
    expect(onOpenLine).toHaveBeenCalledWith('ui/Main.sel', 6);
  });
  it('a passed run: PASSED and the counts, no failing line', async () => {
    m.playTest.mockResolvedValue(REP);
    m.reportData.mockImplementation(reports());
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    const sum = await screen.findByTestId('run-summary');
    expect(within(sum).getByTestId('run-summary-status')).toHaveTextContent('PASSED');
    await within(sum).findByTestId('run-summary-counts');
    expect(within(sum).queryByTestId('run-summary-fail')).toBeNull();
  });
});

describe('B3: no full script in the run report', () => {
  it('excerpt: the failing line with 3 before and 3 after, clipped at the ends', () => {
    expect(excerpt(MAIN, 6).map((l) => l.n)).toEqual([3, 4, 5, 6, 7, 8, 9]);
    expect(excerpt(MAIN, 6).find((l) => l.fail)!.text).toBe('click id@a');
    expect(excerpt(MAIN, 1).map((l) => l.n)).toEqual([1, 2, 3, 4]);
    expect(excerpt(MAIN, 10).map((l) => l.n)).toEqual([7, 8, 9, 10]);
    expect(excerpt('a\r\nb\r\nc', 2).map((l) => l.text)).toEqual(['a', 'b', 'c']);
    expect(excerpt(MAIN, 99)).toEqual([]);
    expect(excerpt(MAIN, NaN)).toEqual([]);
  });
  it('a failed run shows the 7 lines around the failure, and not the whole script', async () => {
    m.playTest.mockResolvedValue({ ...REP, error: ['pay', 6, 'ui/Main.sel', 'boom'] });
    m.reportData.mockImplementation(reports(selTest({ status: false })));
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    const overlay = await screen.findByTestId('run-report');
    const ex = await within(overlay).findByTestId('run-excerpt');
    expect(ex.querySelectorAll('.run-excerpt-line')).toHaveLength(7);
    expect(ex.querySelector('.run-excerpt-line.fail')).toHaveTextContent('6click id@a');
    await within(overlay).findByText('Selenium test');
    expect(overlay.textContent).not.toContain('FULL-SCRIPT-MARKER');
    expect(within(overlay).queryByText('Show script')).toBeNull();
  });
  it('a failure in an imported file reads that file for the excerpt', async () => {
    m.readSel.mockResolvedValue('a\r\nb\r\nc\r\nd\r\ne');
    m.playTest.mockResolvedValue({ ...REP, error: ['x', 3, 'lib\\Common.sel', 'boom'] });
    m.reportData.mockImplementation(reports(selTest({ status: false })));
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    const ex = await screen.findByTestId('run-excerpt');
    expect(m.readSel).toHaveBeenCalledWith('lib/Common.sel');
    expect(ex.querySelector('.fail')).toHaveTextContent('3c');
  });
  it('a passed run shows no script at all', async () => {
    m.playTest.mockResolvedValue(REP);
    m.reportData.mockImplementation(reports());
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    const overlay = await screen.findByTestId('run-report');
    await within(overlay).findByText('Selenium test');
    expect(overlay.textContent).not.toContain('FULL-SCRIPT-MARKER');
    expect(within(overlay).queryByTestId('run-excerpt')).toBeNull();
  });
  it('the Reports tab keeps the full script, collapsed behind "Show script"', async () => {
    m.reportData.mockResolvedValue(selTest());
    render(<ReportViewer dataUrl="/reports/run7/ui_Main.data.json" onBack={() => {}} onOpenTrace={() => {}} onOpenReport={() => {}} />);
    const sum = await screen.findByText('Show script');
    const det = sum.closest('details')!;
    expect(det.open).toBe(false);
    expect(det.textContent).toContain('FULL-SCRIPT-MARKER');
  });
});

// ---------------------------------------------------------------------------------------------------------------
describe('C1: click to widen the file list, not hover', () => {
  const files = { 'ui/a-very-long-file-name-that-will-not-fit-in-the-column.sel': 'open chrome\n' };
  const mount = async () => {
    m.testcaseFiles.mockResolvedValue(Object.keys(files).map((p) => ({ path: p, attr: '' })));
    m.readSel.mockResolvedValue('open chrome\n');
    const v = render(<TestFilesView />);
    await waitFor(() => expect(screen.getByTestId('tf-list-wide')).toBeInTheDocument());
    return v;
  };
  it('hover and focus do nothing; the toolbar toggle widens and narrows, and is remembered', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const v = await mount();
    const list = screen.getByTestId('tf-list');
    fireEvent.mouseEnter(list);
    fireEvent.focus(list);
    act(() => { vi.advanceTimersByTime(1000); });
    expect(list.className).not.toMatch(/\bwide\b/);
    const t = screen.getByTestId('tf-list-wide');
    expect(t).toHaveAttribute('aria-pressed', 'false');
    fireEvent.click(t);
    expect(screen.getByTestId('tf-list').className).toMatch(/\bwide\b/);
    expect(t).toHaveAttribute('aria-pressed', 'true');
    expect(t).toHaveAttribute('aria-label', 'Widen the file list'); // one name; the state is aria-pressed
    expect(loadListWide()).toBe(true);
    fireEvent.mouseLeave(list);
    fireEvent.blur(list);
    expect(screen.getByTestId('tf-list').className).toMatch(/\bwide\b/); // leaving doesn't narrow it
    v.unmount();
    await mount();
    expect(screen.getByTestId('tf-list').className).toMatch(/\bwide\b/); // remembered
    fireEvent.click(screen.getByTestId('tf-list-wide'));
    expect(screen.getByTestId('tf-list').className).not.toMatch(/\bwide\b/);
    expect(loadListWide()).toBe(false);
  });
  it('the toggle sits next to « ⊞ ⊟, and storage that throws is harmless', async () => {
    const spy = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('denied'); });
    const spy2 = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); });
    try {
      await mount();
      const head = screen.getByTestId('tf-list-wide').parentElement!;
      expect(head.className).toBe('tf-list-head');
      fireEvent.click(screen.getByTestId('tf-list-wide'));
      expect(screen.getByTestId('tf-list').className).toMatch(/\bwide\b/);
    } finally {
      spy.mockRestore();
      spy2.mockRestore();
    }
  });
});

// ---------------------------------------------------------------------------------------------------------------
describe('D1: the failure line opens the failing line', () => {
  it('the row opens the failing file at the line (the script, or an import by its relative path)', async () => {
    const onOpenLine = vi.fn();
    const onExit = vi.fn();
    m.playTest.mockResolvedValueOnce({ error: ['pay', 6, 'C:\\gatf\\tests\\ui\\Main.sel', 'boom'] });
    const r = render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={onExit} onOpenLine={onOpenLine} />);
    fireEvent.click(await screen.findByTestId('run-fail-row'));
    expect(onOpenLine).toHaveBeenCalledWith('ui/Main.sel', 6);
    expect(onExit).not.toHaveBeenCalled();
    r.unmount();
    m.playTest.mockResolvedValueOnce({ error: ['x', 3, 'lib\\Common.sel', 'boom'] });
    m.readSel.mockResolvedValue('a\nb\nc');
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={onExit} onOpenLine={onOpenLine} />);
    const row = await screen.findByTestId('run-fail-row');
    fireEvent.click(row.querySelector('button.tf-problem-open')!); // the line is a real button (keyboard), Report its sibling
    expect(onOpenLine).toHaveBeenLastCalledWith('lib/Common.sel', 3);
    expect(onOpenLine).toHaveBeenCalledTimes(2);
    expect(row.querySelector('[role=button]')).toBeNull(); // no button inside a button-like row
  });
  it('a "Report" link on the row opens the overlay (and doesn\'t leave the runner)', async () => {
    const onOpenLine = vi.fn();
    m.playTest.mockResolvedValue({ ...REP, error: ['pay', 6, 'ui/Main.sel', 'boom'] });
    m.reportData.mockImplementation(reports(selTest({ status: false })));
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} onOpenLine={onOpenLine} />);
    await screen.findByTestId('run-report');
    fireEvent.click(screen.getByLabelText('Hide the report'));
    expect(screen.queryByTestId('run-report')).toBeNull();
    fireEvent.click(within(screen.getByTestId('run-fail-row')).getByText('Report'));
    expect(screen.getByTestId('run-report')).toBeInTheDocument();
    expect(onOpenLine).not.toHaveBeenCalled();
  });
  it('SelCodeMirror: a flash jump lights the line, and the light goes after 2 s', async () => {
    // jsdom has no layout: CodeMirror's measure (run by the fake animation frame) needs Range rects
    const R = Range.prototype as unknown as Record<string, unknown>;
    R.getClientRects ??= () => [] as unknown as DOMRectList;
    R.getBoundingClientRect ??= () => new DOMRect(0, 0, 0, 0);
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const onFlashed = vi.fn();
    const { container } = render(<SelCodeMirror value={MAIN} filePath="ui/Main.sel" gotoLine={6} gotoSeq={1} flashGoto onFlashed={onFlashed} />);
    const view = EditorView.findFromDOM(container.querySelector('.cm-content') as HTMLElement)!;
    expect(view.state.doc.lineAt(view.state.selection.main.head).number).toBe(6);
    const lit = container.querySelector('.cm-flash-line') as HTMLElement;
    expect(lit).toBeTruthy();
    expect(lit.textContent).toBe('click id@a');
    expect(onFlashed).toHaveBeenCalledTimes(1);
    act(() => { vi.advanceTimersByTime(FLASH_MS + 50); });
    expect(container.querySelector('.cm-flash-line')).toBeNull();
    expect(rulesFor('.scm .cm-flash-line')).toMatch(/animation\s*:[^;]*2s/);
  });
  it('Test Files: Run, fail, click the row: back in the editor, at the failing line, lit', async () => {
    const path = 'ui/Main.sel';
    m.testcaseFiles.mockResolvedValue([{ path, attr: '' }, { path: 'lib/Common.sel', attr: '' }]);
    m.readSel.mockImplementation(async (p: string) => (p === path ? MAIN : 'x\ny\nz\nw'));
    m.playTest.mockResolvedValue({ error: ['pay', 6, 'ui\\Main.sel', 'boom'] });
    const { container } = render(<TestFilesView pendingOpen={path} />);
    await waitFor(() => expect(container.querySelector('.cm-content')).toBeTruthy());
    await act(async () => {});
    fireEvent.click(screen.getByText('▶ Run').closest('button')!);
    fireEvent.click(await screen.findByTestId('run-fail-row'));
    await waitFor(() => expect(container.querySelector('.cm-flash-line')).toBeTruthy());
    expect(container.querySelector('.cm-flash-line')!.textContent).toBe('click id@a');
    const view = EditorView.findFromDOM(container.querySelector('.cm-content') as HTMLElement)!;
    expect(view.state.doc.lineAt(view.state.selection.main.head).number).toBe(6);
  });
  it('Test Files: a failure in an imported file opens that file at the line', async () => {
    const path = 'ui/Main.sel';
    m.testcaseFiles.mockResolvedValue([{ path, attr: '' }, { path: 'lib/Common.sel', attr: '' }]);
    m.readSel.mockImplementation(async (p: string) => (p === path ? MAIN : 'x\ny\nzz-failing\nw'));
    m.playTest.mockResolvedValue({ error: ['x', 3, 'lib\\Common.sel', 'boom'] });
    const { container } = render(<TestFilesView pendingOpen={path} />);
    await waitFor(() => expect(container.querySelector('.cm-content')).toBeTruthy());
    await act(async () => {});
    fireEvent.click(screen.getByText('▶ Run').closest('button')!);
    fireEvent.click(await screen.findByTestId('run-fail-row'));
    await waitFor(() => expect(container.querySelector('.cm-flash-line')?.textContent).toBe('zz-failing'));
    expect(container.querySelector('.tf-tab.on .tf-tab-name')).toHaveTextContent('Common.sel');
  });
});

// ---------------------------------------------------------------------------------------------------------------
describe('D2: the error shows its type', () => {
  it('runErrorOf / errorText', () => {
    expect(runErrorOf({ error: ['s', 1114, 'a\\b.sel', 'empty String'], errorType: 'NumberFormatException' }, 'x.sel'))
      .toEqual({ line: 1114, file: 'a/b.sel', msg: 'empty String', type: 'NumberFormatException' });
    expect(runErrorOf({ error: ['s', 2, '', 'm', 'IllegalStateException'] }, 'x.sel')!.type).toBe('IllegalStateException');
    expect(runErrorOf({ error: ['s', 2, '', 'm', '<b>bad</b>'] }, 'x.sel')!.type).toBeUndefined();
    expect(runErrorOf({ error: 'text' }, 'x.sel')).toBeNull();
    expect(errorText('empty String', 'NumberFormatException')).toBe('NumberFormatException: empty String');
    expect(errorText('NumberFormatException: empty String', 'NumberFormatException')).toBe('NumberFormatException: empty String');
    expect(errorText('Element not found', undefined)).toBe('Element not found');
  });
  it('the runner row and status show the type first (NumberFormatException: empty String); without a type, the text is unchanged', async () => {
    m.playTest.mockResolvedValueOnce({ error: ['s', 1114, 'ui/Main.sel', 'empty String'], errorType: 'NumberFormatException' });
    const r = render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    expect(await screen.findByText('ui/Main.sel: NumberFormatException: empty String')).toBeInTheDocument();
    expect(screen.getByText('Run failed — NumberFormatException: empty String')).toBeInTheDocument();
    r.unmount();
    m.playTest.mockResolvedValueOnce({ error: ['s', 1114, 'ui/Main.sel', 'empty String'] });
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    expect(await screen.findByText('ui/Main.sel: empty String')).toBeInTheDocument();
    expect(screen.getByText('Run failed — empty String')).toBeInTheDocument();
  });
});
