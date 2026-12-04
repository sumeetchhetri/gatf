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
// Δ243b: the tester bugs of 2026-12-04 in the console editor and runner. Every test here fails on the base:
//  1 .props / non-.sel files blank (CSS), 2 Ctrl/Cmd-F over the whole file (CodeMirror search), 4 a pause inside an
//  imported file + the file-text guard, 5 the run's report overlay, 6 "Writing report…" + late report links,
//  7 CRLF files opening "unsaved". Item 3 (pick verb) is in SnapshotPicker.test.tsx and livePicker.test.ts.
// Layout (items 1, 2) is also checked in a real browser: e2e/tests/app-bugfixes-243.spec.ts.
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { EditorView } from '@codemirror/view';
import { SearchQuery, findNext, setSearchQuery, getSearchQuery, searchPanelOpen } from '@codemirror/search';
import type { RunPaused } from './api';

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

import { detectEol, splitEol, toLf, withEol } from './editor/eol';
import { getFileText, isSameRunFile, normRunFile, playTestReport, NotFileTextError } from './api';
import SelCodeMirror from './components/SelCodeMirror';
import SelRunner from './components/SelRunner';
import TestFilesView from './views/TestFilesView';

const realFetch = globalThis.fetch;
beforeEach(() => {
  Object.values(m).forEach((f) => f.mockReset());
  m.issueApis.mockResolvedValue([]);
  m.stopRun.mockResolvedValue({});
  Element.prototype.scrollIntoView = vi.fn();
  // anything the views fetch directly (heal, plugins…) answers 404
  globalThis.fetch = vi.fn(async () => new Response('{}', { status: 404 })) as unknown as typeof fetch;
});
afterEach(() => {
  globalThis.fetch = realFetch;
  vi.useRealTimers();
  window.location.hash = '';
});

// ---------------------------------------------------------------------------------------------------------------
describe('item 1: a non-.sel file is not blank', () => {
  const css = readFileSync(resolve(process.cwd(), 'src/styles.css'), 'utf8');
  /** the declarations of every rule whose selector list names `sel` */
  const rulesFor = (sel: string) =>
    [...css.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)]
      .filter(([, s]) => s.split(',').map((x) => x.trim().replace(/\s+/g, ' ')).includes(sel))
      .map(([, , body]) => body);
  it('the plain editor stays a row (gutter | textarea) inside the editor column', () => {
    const ce = rulesFor('.tf-edit-main > .ce');
    expect(ce.length).toBeGreaterThan(0);
    for (const body of ce) expect(body).not.toMatch(/flex-direction\s*:\s*column/);
    expect(rulesFor('.ce').join(';')).toMatch(/display\s*:\s*flex/);
    // the CodeMirror host is still the column it needs
    expect(rulesFor('.tf-edit-main > .scm').join(';')).toMatch(/flex-direction\s*:\s*column/);
  });
});

// ---------------------------------------------------------------------------------------------------------------
describe('item 2: Ctrl/Cmd-F searches the whole file', () => {
  const big = Array.from({ length: 2000 }, (_, i) => (i === 1899 ? 'click id@needleWord' : 'type "x" id@field' + i)).join('\n');
  it('opens the editor search, and a match on line 1,900 is selected and scrolled to', async () => {
    const { container } = render(<SelCodeMirror value={big} filePath="big.sel" />);
    const content = container.querySelector('.cm-content') as HTMLElement;
    const view = EditorView.findFromDOM(content)!;
    expect(view).toBeTruthy();
    const ev = new KeyboardEvent('keydown', { key: 'f', code: 'KeyF', keyCode: 70, ctrlKey: true, bubbles: true, cancelable: true });
    act(() => { content.dispatchEvent(ev); });
    expect(searchPanelOpen(view.state)).toBe(true);
    expect(container.querySelector('.cm-search')).toBeTruthy();
    expect(container.querySelector('.cm-panels-top .cm-search')).toBeTruthy(); // search({top: true})
    act(() => {
      view.dispatch({ effects: setSearchQuery.of(new SearchQuery({ search: 'needleWord' })) });
      findNext(view);
    });
    expect(getSearchQuery(view.state).search).toBe('needleWord');
    const sel = view.state.selection.main;
    expect(view.state.doc.lineAt(sel.from).number).toBe(1900);
    expect(view.state.sliceDoc(sel.from, sel.to)).toBe('needleWord');
  });
});

// ---------------------------------------------------------------------------------------------------------------
describe('item 4: the run follows a pause into an imported file', () => {
  const MAIN = 'open chrome\n@call "Login"\nclick id@done';
  const COMMON = 'goto http://x\r\ntype "u" id@user\r\nclick id@login';
  const never = () => new Promise<RunPaused>(() => {});

  it.each([
    ['a 243a path', 'lib/Common.sel'],
    ['a Windows path from an older server', 'lib\\Common.sel'],
  ])('loads the import (%s), names it in the header, highlights its line, and goes back on leaving it', async (_n, file) => {
    vi.useFakeTimers();
    m.playTest.mockReturnValue(never());
    m.readSel.mockResolvedValue(COMMON);
    const polls: RunPaused[] = [
      { is_paused: true, line: 2, file, running: true },
      { is_paused: true, line: 3, file, running: true },
      { is_paused: false, file, running: true },
      { is_paused: true, line: 3, file: 'ui/Main.sel', running: true },
    ];
    m.pausedLine.mockImplementation(async () => polls.shift() ?? { running: true });
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    expect(screen.getByTestId('run-file').textContent).toBe('ui/Main.sel');
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(m.readSel).toHaveBeenCalledWith('lib/Common.sel');
    expect(screen.getByTestId('run-file').textContent).toContain('lib/Common.sel');
    expect(screen.getByText('Paused at line 2 in lib/Common.sel.')).toBeInTheDocument();
    expect(document.querySelector('.dbg-cur')).toHaveTextContent('type "u" id@user');
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(document.querySelector('.dbg-cur')).toHaveTextContent('click id@login');
    expect(m.readSel).toHaveBeenCalledTimes(1); // read once, cached
    await act(async () => vi.advanceTimersByTimeAsync(1000)); // running again: back to the script
    expect(screen.getByTestId('run-file').textContent).toBe('ui/Main.sel');
    await act(async () => vi.advanceTimersByTimeAsync(1000)); // paused in the script itself
    expect(screen.getByText('Paused at line 3.')).toBeInTheDocument();
    expect(document.querySelector('.dbg-cur')).toHaveTextContent('click id@done');
  });

  it('the script itself, in any spelling, is not an import; an unreadable import says why and highlights nothing', async () => {
    expect(isSameRunFile('UI\\Main.sel', 'ui/Main.sel')).toBe(true);
    expect(isSameRunFile('D:\\gatf-jar\\testcases\\ui\\Main.sel', 'ui/Main.sel')).toBe(true);
    expect(isSameRunFile('/home/t/testcases/ui/Main.sel', 'ui/Main.sel')).toBe(true);
    expect(isSameRunFile(undefined, 'ui/Main.sel')).toBe(true);
    expect(isSameRunFile('lib/ui/Main.sel', 'ui/Main.sel')).toBe(false);
    expect(isSameRunFile('UI/Main.sel', 'ui/Main.sel')).toBe(false); // a "/" path keeps its case (Linux)
    expect(isSameRunFile('Common.sel', 'ui/Main.sel')).toBe(false);
    expect(normRunFile('.\\a\\b.sel')).toBe('a/b.sel');

    vi.useFakeTimers();
    m.playTest.mockReturnValue(never());
    m.readSel.mockRejectedValue(new Error('HTTP 400'));
    m.pausedLine.mockResolvedValue({ is_paused: true, line: 2, file: 'Common.sel', running: true });
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(screen.getByTestId('run-file-note').textContent).toMatch(/Paused in Common\.sel; it could not be opened \(HTTP 400\)/);
    expect(document.querySelector('.dbg-cur')).toBeNull(); // never line 2 of the wrong file
  });
});

describe('item 4: opening a file shows its own text or an error', () => {
  const reply = (body: string, type: string) =>
    vi.fn(async () => new Response(body, { status: 200, headers: { 'Content-Type': type } })) as unknown as typeof fetch;
  it('refuses a JavaScript bundle or an HTML page served for a file', async () => {
    globalThis.fetch = reply('/*! jQuery v3.7.1 | (c) OpenJS Foundation */!function(e,t){"use strict"}', 'application/javascript');
    await expect(getFileText('/testcases?testcaseFileName=Pharmacy/Cr.sel', 'Pharmacy/Cr.sel')).rejects.toBeInstanceOf(NotFileTextError);
    globalThis.fetch = reply('<!DOCTYPE html><html><head><script src="html2canvas.min.js"></script>', 'text/html');
    await expect(getFileText('/testcases?x', 'Pharmacy/Cr.sel')).rejects.toThrow(/did not return the text of Pharmacy\/Cr\.sel \(got text\/html\)/);
    // a mislabelled page is caught by its content
    globalThis.fetch = reply('\n<!doctype html><html lang="en">', 'text/plain');
    await expect(getFileText('/testcases?x', 'a.props')).rejects.toThrow(/an HTML page/);
    globalThis.fetch = reply('open chrome\r\ngoto http://x', 'text/plain; charset=utf-8');
    await expect(getFileText('/testcases?x', 'a.sel')).resolves.toBe('open chrome\r\ngoto http://x');
    // a .txt / .json fixture may hold HTML: only .sel and .props are sniffed
    globalThis.fetch = reply('<html><body>fixture</body></html>', 'text/plain');
    await expect(getFileText('/testcases?x', 'data/page.txt')).resolves.toContain('fixture');
    // and the editor's api.readSel goes through the guard
    const realApi = (await vi.importActual<typeof import('./api')>('./api')).api;
    globalThis.fetch = reply('<!DOCTYPE html><html>', 'text/html');
    await expect(realApi.readSel('Pharmacy/Cr_pharmacy_138013_packingunitop.sel')).rejects.toBeInstanceOf(NotFileTextError);
  });
});

// ---------------------------------------------------------------------------------------------------------------
describe('items 5, 6: the run report opens in the runner; Writing report…; late links', () => {
  const MAIN = 'open chrome\nclick id@go';
  const selTest = (extra: Record<string, unknown> = {}) => ({
    type: 'selenium-test', name: 'Main', status: 'passed', steps: [], ...extra,
  });

  it('playTest.report opens this run\'s report in the overlay, with the new-tab and Reports links', async () => {
    m.pausedLine.mockResolvedValue({});
    m.playTest.mockResolvedValue({ report: '/reports/run7/ui_Main.html', reportIndex: '/reports/run7/selenium-index.html' });
    m.reportData.mockResolvedValue(selTest());
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    expect(await screen.findByTestId('run-report')).toBeInTheDocument();
    expect(m.reportData).toHaveBeenCalledWith('/reports/run7/ui_Main.data.json');
    expect(screen.getByText('Run complete.')).toBeInTheDocument();
    const tabs = screen.getAllByText('Open in new tab ↗');
    expect(tabs[0]).toHaveAttribute('href', '/reports/run7/ui_Main.html');
    expect(tabs[0]).toHaveAttribute('target', '_blank');
    expect(screen.getAllByText('Open Reports →').length).toBeGreaterThan(0);
    fireEvent.click(screen.getByLabelText('Hide the report'));
    expect(screen.queryByTestId('run-report')).toBeNull();
    fireEvent.click(screen.getByText('Show report'));
    expect(screen.getByTestId('run-report')).toBeInTheDocument();
  });

  it('a failed run opens its report too; an older server (no report) keeps today\'s text; foreign URLs are ignored', async () => {
    m.pausedLine.mockResolvedValue({});
    m.reportData.mockResolvedValue(selTest({ status: 'failed' }));
    m.playTest.mockResolvedValueOnce({ error: ['click id@go', 2, 'ui\\Main.sel', 'Element not found'], report: '/reports/run8/ui_Main.html' });
    const r = render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    expect(await screen.findByTestId('run-report')).toBeInTheDocument();
    expect(screen.getByText('Run failed — Element not found')).toBeInTheDocument();
    expect(screen.getByText('ui/Main.sel: Element not found')).toBeInTheDocument();
    r.unmount();
    m.playTest.mockResolvedValueOnce({});
    const r2 = render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} />);
    expect(await screen.findByText('Run complete — see the Reports tab.')).toBeInTheDocument();
    expect(screen.queryByTestId('run-report')).toBeNull();
    r2.unmount();
    expect(playTestReport({ report: 'https://evil.example/x.html' })).toBeNull();
    expect(playTestReport({ report: '//evil.example/x.html' })).toBeNull();
    expect(playTestReport({ report: '/\\evil.example/x.html' })).toBeNull(); // a browser reads /\host as another origin
    expect(playTestReport({ report: '/\t/evil.example/x.html' })).toBeNull();
    expect(playTestReport({ report: '/app/x.html' })).toBeNull(); // only /reports/
    expect(playTestReport({ report: '/reports/../gatf-config.json' })).toBeNull();
    expect(playTestReport({ report: '/reports/r/a.html', reportIndex: 'https://x/y' })!.index).toBeUndefined();
    expect(playTestReport({ report: 'reports/r/a.html' })).toEqual({ html: '/reports/r/a.html', data: '/reports/r/a.data.json', index: undefined });
  });

  it('Watch: "Writing report…" from the last step until playTest answers; the overlay keeps the editor focused', async () => {
    vi.useFakeTimers();
    let resolve!: (v: RunPaused) => void;
    m.playTest.mockReturnValue(new Promise((r) => (resolve = r)));
    // the previous run's "report" phase is still there when this run starts: not this run's
    const polls: RunPaused[] = [{ running: false, phase: 'report' }, { is_paused: false, line: 1, running: true, phase: 'steps' }, { running: false }];
    m.pausedLine.mockImplementation(async () => polls.shift() ?? { running: false });
    m.reportData.mockResolvedValue(selTest());
    const editor = document.createElement('textarea');
    document.body.appendChild(editor);
    editor.focus();
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} embedded />);
    await act(async () => vi.advanceTimersByTimeAsync(1000)); // not started yet: running:false is not "writing"
    expect(screen.getByTestId('run-status').textContent).not.toMatch(/Writing report/);
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    await act(async () => vi.advanceTimersByTimeAsync(1000)); // the steps are over
    expect(screen.getByTestId('run-status').textContent).toBe('Writing report…');
    await act(async () => resolve({ report: '/reports/run9/ui_Main.html' }));
    await act(async () => vi.advanceTimersByTimeAsync(0));
    expect(screen.getByTestId('run-status').textContent).toBe('Run complete.');
    expect(screen.getByTestId('run-report')).toBeInTheDocument();
    expect(document.activeElement).toBe(editor);
    editor.remove();
  });

  it('phase "report" alone (running still true) also reads as Writing report…', async () => {
    vi.useFakeTimers();
    m.playTest.mockReturnValue(new Promise(() => {}));
    const polls: RunPaused[] = [{ is_paused: false, running: true, phase: 'steps' }, { running: true, phase: 'report' }];
    m.pausedLine.mockImplementation(async () => polls.shift() ?? { running: true, phase: 'report' });
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} embedded />);
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(screen.getByTestId('run-status').textContent).toBe('Running…');
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(screen.getByTestId('run-status').textContent).toBe('Writing report…');
  });

  it('re-reads the report every 2 s while it is missing or pendingAssets, and stops after 2 min at most', async () => {
    vi.useFakeTimers();
    m.pausedLine.mockResolvedValue({});
    m.playTest.mockResolvedValue({ report: '/reports/run10/ui_Main.html' });
    const pending = selTest({ pendingAssets: true });
    m.reportData
      .mockRejectedValueOnce(new Error('HTTP 404 for x')) // the page is not written yet
      .mockRejectedValueOnce(new Error('HTTP 404 for x'))
      .mockResolvedValueOnce(pending)
      .mockResolvedValueOnce(pending)
      .mockResolvedValue(selTest({ pendingAssets: false, video: 'trace/video.webm' }));
    render(<SelRunner filePath="ui/Main.sel" code={MAIN} onExit={() => {}} embedded />);
    await act(async () => vi.advanceTimersByTimeAsync(0));
    expect(screen.getByText('Waiting for the report to be written…')).toBeInTheDocument();
    await act(async () => vi.advanceTimersByTimeAsync(2000)); // 2nd read: still 404
    await act(async () => vi.advanceTimersByTimeAsync(2000)); // 3rd: pending
    expect(screen.getByTestId('report-pending')).toBeInTheDocument();
    await act(async () => vi.advanceTimersByTimeAsync(2000)); // 4th: pending
    await act(async () => vi.advanceTimersByTimeAsync(2000)); // 5th: done
    expect(screen.queryByTestId('report-pending')).toBeNull();
    const calls = m.reportData.mock.calls.length;
    expect(calls).toBe(5);
    await act(async () => vi.advanceTimersByTimeAsync(10_000));
    expect(m.reportData.mock.calls.length).toBe(calls); // stopped once nothing is pending

  });

  it('a report that never finishes is re-read for at most 2 minutes', async () => {
    vi.useFakeTimers();
    m.pausedLine.mockResolvedValue({});
    m.playTest.mockResolvedValue({ report: '/reports/run11/ui_Main.html' });
    const MAIN = 'open chrome';
    m.reportData.mockResolvedValue(selTest({ pendingAssets: true }));
    const r = render(<SelRunner filePath="ui/Other.sel" code={MAIN} onExit={() => {}} embedded />);
    await act(async () => vi.advanceTimersByTimeAsync(0));
    for (let i = 0; i < 300; i++) await act(async () => vi.advanceTimersByTimeAsync(2000));
    expect(m.reportData.mock.calls.length).toBeLessThanOrEqual(61);
    expect(m.reportData.mock.calls.length).toBeGreaterThanOrEqual(55);
    r.unmount();
  });
});

// ---------------------------------------------------------------------------------------------------------------
describe('item 7: CRLF files do not open unsaved, and keep CRLF on save', () => {
  it('eol helpers', () => {
    expect(detectEol('a\r\nb\r\nc')).toBe('\r\n');
    expect(detectEol('a\nb')).toBe('\n');
    expect(detectEol('one line')).toBe('\n');
    expect(detectEol('a\r\nb\r\nc\nd')).toBe('\r\n'); // mostly CRLF
    expect(toLf('a\r\nb\r\n')).toBe('a\nb\n');
    expect(withEol('a\nb\r\nc\n', '\r\n')).toBe('a\r\nb\r\nc\r\n');
    expect(withEol('a\r\nb', '\n')).toBe('a\nb');
    expect(splitEol('x\r\ny')).toEqual({ eol: '\r\n', text: 'x\ny' });
  });

  it('Ctrl/Cmd-S saves from the search bar too', () => {
    const onSave = vi.fn();
    const { container } = render(<SelCodeMirror value={'open chrome\n'} filePath="a.sel" onSave={onSave} />);
    const content = container.querySelector('.cm-content') as HTMLElement;
    act(() => { content.dispatchEvent(new KeyboardEvent('keydown', { key: 'f', keyCode: 70, ctrlKey: true, bubbles: true, cancelable: true })); });
    const input = container.querySelector('.cm-search input[name=search]') as HTMLInputElement;
    const ev = new KeyboardEvent('keydown', { key: 's', keyCode: 83, ctrlKey: true, bubbles: true, cancelable: true });
    act(() => { input.dispatchEvent(ev); });
    expect(onSave).toHaveBeenCalledTimes(1);
    expect(ev.defaultPrevented).toBe(true);
  });

  it('SelCodeMirror: a CRLF value (open, or an external change) is not an edit', async () => {
    const onChange = vi.fn();
    const { container, rerender } = render(<SelCodeMirror value={'open chrome\r\nclick id@a\r\n'} onChange={onChange} filePath="a.sel" />);
    const view = EditorView.findFromDOM(container.querySelector('.cm-content') as HTMLElement)!;
    expect(view.state.doc.toString()).toBe('open chrome\nclick id@a\n');
    rerender(<SelCodeMirror value={'open chrome\r\nclick id@a\r\n'} onChange={onChange} filePath="a.sel" />);
    rerender(<SelCodeMirror value={'open chrome\r\nclick id@b\r\n'} onChange={onChange} filePath="a.sel" />);
    expect(view.state.doc.toString()).toBe('open chrome\nclick id@b\n');
    expect(onChange).not.toHaveBeenCalled();
    act(() => { view.dispatch({ changes: { from: 0, insert: '# ' } }); }); // a real edit still reports
    expect(onChange).toHaveBeenCalledWith('# open chrome\nclick id@b\n');
  });

  const files: Record<string, string> = {
    'Billing/Gap_140226.sel': 'open chrome\r\ngoto http://x\r\nclick id@go\r\n',
    'Billing/app.props': 'a=1\r\nb=2\r\n',
    'Billing/lf.sel': 'open chrome\nclick id@go\n',
  };
  const disk: Record<string, string> = {};
  const openIn = async (path: string) => {
    Object.assign(disk, files);
    m.testcaseFiles.mockResolvedValue(Object.keys(files).map((p) => ({ path: p, attr: '' })));
    m.readSel.mockImplementation(async (p: string) => disk[p]);
    m.saveSel.mockImplementation(async (p: string, t: string) => { disk[p] = t; return { ok: true }; });
    const v = render(<TestFilesView pendingOpen={path} />);
    await waitFor(() => expect(m.readSel).toHaveBeenCalledWith(path));
    return v;
  };
  const runBtn = () => screen.getByText('▶ Run').closest('button') as HTMLButtonElement;
  const saveBtn = () => screen.getAllByRole('button').find((b) => /^Save/.test(b.textContent || '')) as HTMLButtonElement;

  it.each([['Billing/Gap_140226.sel'], ['Billing/app.props']])('%s opens clean (Run enabled), and a save keeps CRLF', async (path) => {
    const { container } = await openIn(path);
    if (path.endsWith('.sel')) {
      await waitFor(() => expect(container.querySelector('.cm-content')).toBeTruthy());
      await act(async () => {});
      expect(runBtn().disabled).toBe(false);
    } else {
      await waitFor(() => expect(container.querySelector('textarea.ce-ta')).toBeTruthy());
    }
    expect(container.querySelector('.tf-tab-dot')).toBeNull();
    expect(saveBtn().disabled).toBe(true);
    // edit, save, re-read from disk: still CRLF throughout
    if (path.endsWith('.sel')) {
      const view = EditorView.findFromDOM(container.querySelector('.cm-content') as HTMLElement)!;
      act(() => { view.dispatch({ changes: { from: view.state.doc.length, insert: 'click id@more\n' } }); });
    } else {
      const ta = container.querySelector('textarea.ce-ta') as HTMLTextAreaElement;
      fireEvent.change(ta, { target: { value: 'a=1\nb=2\nc=3\n' } });
    }
    expect(container.querySelector('.tf-tab-dot')).toBeTruthy();
    await act(async () => { fireEvent.click(saveBtn()); });
    await waitFor(() => expect(m.saveSel).toHaveBeenCalled());
    const written = m.saveSel.mock.calls[0][1] as string;
    expect(written).toMatch(/\r\n/);
    expect(written.replace(/\r\n/g, '')).not.toMatch(/\n/); // every break is CRLF
    expect(disk[path]).toBe(written);
    await waitFor(() => expect(container.querySelector('.tf-tab-dot')).toBeNull());
  });

  it('an LF file stays LF', async () => {
    const { container } = await openIn('Billing/lf.sel');
    await waitFor(() => expect(container.querySelector('.cm-content')).toBeTruthy());
    const view = EditorView.findFromDOM(container.querySelector('.cm-content') as HTMLElement)!;
    act(() => { view.dispatch({ changes: { from: 0, insert: '# x\n' } }); });
    await act(async () => { fireEvent.click(saveBtn()); });
    await waitFor(() => expect(m.saveSel).toHaveBeenCalled());
    expect(m.saveSel.mock.calls[0][1]).toBe('# x\nopen chrome\nclick id@go\n');
  });
});
