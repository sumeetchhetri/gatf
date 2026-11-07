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
// Δ202: the editor-side components: SelDebugger (init, WS push with SSE fallback, steps, breakpoints, F-keys,
// file switch, end-of-session trace link), SelRunner (play + pausedLine polling), TestCaseEditor (list/form CRUD,
// play) and the plain CodeEditor. The api module is mocked per call; LivePane is stubbed (it has its own tests).
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import type { DbgResponse, RunPaused } from '../api';

const m = vi.hoisted(() => ({
  dbg: vi.fn(),
  readSel: vi.fn(),
  playTest: vi.fn(),
  pausedLine: vi.fn(),
  pauseEl: vi.fn(),
  restartSubtest: vi.fn(),
  stopRun: vi.fn(),
  misc: vi.fn(),
  addCase: vi.fn(),
  updateCase: vi.fn(),
  deleteCase: vi.fn(),
  playApiTest: vi.fn(),
}));
vi.mock('../api', async (orig) => {
  const real = await orig<typeof import('../api')>();
  return {
    ...real,
    api: {
      ...real.api,
      ...m,
      debugStreamUrl: (sid: string) => '/sse?sessionId=' + sid,
      debugWsUrl: () => 'ws://test/gatfjdb',
    },
  };
});
vi.mock('./LivePane', () => ({ default: ({ active }: { active: boolean }) => <div data-testid="live">{active ? 'live-on' : 'live-off'}</div> }));

import SelDebugger from './SelDebugger';
import SelRunner from './SelRunner';
import TestCaseEditor from './TestCaseEditor';
import CodeEditor from './CodeEditor';

// ---- fake push channels ----
class FakeWS {
  static all: FakeWS[] = [];
  static throwOnCreate = false;
  sent: string[] = [];
  closed = false;
  onopen: (() => void) | null = null;
  onmessage: ((e: { data: string }) => void) | null = null;
  onerror: (() => void) | null = null;
  onclose: (() => void) | null = null;
  constructor(public url: string) {
    if (FakeWS.throwOnCreate) throw new Error('no ws');
    FakeWS.all.push(this);
  }
  send(s: string) {
    this.sent.push(s);
  }
  close() {
    this.closed = true;
  }
  push(o: unknown) {
    act(() => this.onmessage?.({ data: typeof o === 'string' ? o : JSON.stringify(o) }));
  }
}
class FakeES {
  static all: FakeES[] = [];
  closed = false;
  onmessage: ((e: { data: string }) => void) | null = null;
  onerror: (() => void) | null = null;
  constructor(public url: string) {
    FakeES.all.push(this);
  }
  close() {
    this.closed = true;
  }
  push(o: unknown) {
    act(() => this.onmessage?.({ data: JSON.stringify(o) }));
  }
}

const CODE = 'open chrome\ngoto http://x\n@call login\nclick #go';
const initOk = (over: Partial<DbgResponse> = {}): DbgResponse => ({ s: true, c: CODE, l: { 'ui/a.sel': [[1], [2], [3], [4]] }, i: 1, ...over });

beforeEach(() => {
  Object.values(m).forEach((f) => f.mockReset());
  m.dbg.mockResolvedValue({ s: true }); // default for commands and the unmount terminate
  FakeWS.all = [];
  FakeWS.throwOnCreate = false;
  FakeES.all = [];
  vi.stubGlobal('WebSocket', FakeWS);
  vi.stubGlobal('EventSource', FakeES);
  Element.prototype.scrollIntoView = vi.fn();
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

const RESTART = 'Re-run the current subtest from its first line and pause there (while running: once the current step finishes)';
const PAUSE = 'Pause where the script is now';
const sentCodes = () => m.dbg.mock.calls.map((c) => c[0]);

describe('<SelDebugger>', () => {
  it('starts paused at the init line, connects the WebSocket and sends the session id', async () => {
    m.dbg.mockResolvedValue({ s: true });
    m.dbg.mockResolvedValueOnce(initOk());
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    expect(screen.getByText('Starting debugger…')).toBeInTheDocument();
    await screen.findByText('Paused.');
    expect(m.dbg.mock.calls[0].slice(0, 3)).toEqual(['0', 'ui/a.sel', '']);
    const sid = m.dbg.mock.calls[0][3] as string;
    expect(sid.length).toBeGreaterThan(8);
    const ws = FakeWS.all[0];
    expect(ws.url).toBe('ws://test/gatfjdb');
    act(() => ws.onopen?.());
    expect(ws.sent).toEqual([sid]);
    expect(document.querySelector('.dbg-cur')).toHaveTextContent('open chrome');
    expect(screen.getByTestId('live')).toHaveTextContent('live-on');
  });

  it('while the browser starts (o=false) it waits, then the first real pause says Paused.', async () => {
    m.dbg.mockResolvedValueOnce(initOk({ o: false }));
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Starting the browser… (breakpoints can be set now)');
    const ws = FakeWS.all[0];
    ws.push({ o: false, p: 2 });
    expect(document.querySelector('.dbg-cur')).toBeNull();
    ws.push({ o: true, p: 2, r: true });
    expect(screen.getByText('Paused.')).toBeInTheDocument();
    expect(document.querySelector('.dbg-cur')).toHaveTextContent('goto http://x');
    ws.push('not json'); // ignored
    ws.push({ r: true, p: 0 });
    expect(document.querySelector('.exec-running')).toBeTruthy();
    expect(screen.getByTitle('Step over (F6)')).toBeDisabled();
  });

  it('step buttons and F-keys send their codes; step-into carries the current source line', async () => {
    m.dbg.mockResolvedValue({ s: true });
    m.dbg.mockResolvedValueOnce(initOk({ i: 3 }));
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    for (const t of ['Continue — run to next breakpoint (F8)', 'Step over (F6)', 'Step out (F7)']) {
      fireEvent.click(screen.getByTitle(t));
      await waitFor(() => expect(screen.getByTitle('Step over (F6)')).toBeEnabled());
    }
    fireEvent.click(screen.getByTitle('Step into (F5)'));
    await waitFor(() => expect(screen.getByTitle('Step over (F6)')).toBeEnabled());
    expect(m.dbg.mock.calls.at(-1)![4]).toBe('@call login');
    for (const k of ['F5', 'F6', 'F7', 'F8']) {
      fireEvent.keyDown(window, { key: k });
      await waitFor(() => expect(screen.getByTitle('Step over (F6)')).toBeEnabled());
    }
    fireEvent.keyDown(window, { key: 'F9' });
    expect(sentCodes().slice(1)).toEqual(['-4', '-3', '-2', '-1', '-1', '-3', '-2', '-4']);
  });

  it('a rejected command shows its message; a thrown one shows the error', async () => {
    m.dbg.mockResolvedValueOnce(initOk()).mockResolvedValueOnce({ s: false, m: 'Not paused' }).mockResolvedValueOnce({ s: false }).mockRejectedValueOnce(new Error('net down'));
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    fireEvent.click(screen.getByTitle('Step over (F6)'));
    expect(await screen.findByText('Not paused')).toBeInTheDocument();
    fireEvent.click(screen.getByTitle('Step over (F6)'));
    expect(await screen.findByText('Command rejected.')).toBeInTheDocument();
    fireEvent.click(screen.getByTitle('Step over (F6)'));
    expect(await screen.findByText('net down')).toBeInTheDocument();
  });

  it('restart subtest reports success, rejection and errors', async () => {
    m.dbg.mockResolvedValueOnce(initOk()).mockResolvedValueOnce({ s: true }).mockResolvedValueOnce({ s: false }).mockRejectedValueOnce(new Error('x'));
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    const b = screen.getByTitle(RESTART);
    fireEvent.click(b);
    expect(await screen.findByText('Subtest restarted.')).toBeInTheDocument();
    expect(sentCodes()[1]).toBe('-8');
    fireEvent.click(b);
    expect(await screen.findByText('Restart rejected.')).toBeInTheDocument();
    fireEvent.click(b);
    expect(await screen.findByText('x')).toBeInTheDocument();
  });

  it('6.0.x: while the script runs (q=false) steps are off, Pause and Restart are on; q=true is paused again', async () => {
    m.dbg.mockResolvedValueOnce(initOk());
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    expect(screen.getByTitle(PAUSE)).toBeDisabled(); // already paused
    const ws = FakeWS.all[0];
    ws.push({ o: true, p: 2, r: true, q: false }); // after Continue: the last line stays shown, the script runs
    expect(screen.getByText('Running…')).toBeInTheDocument();
    expect(screen.getByTitle('Step over (F6)')).toBeDisabled();
    expect(screen.getByTitle(RESTART)).toBeEnabled();
    fireEvent.click(screen.getByTitle(PAUSE));
    await waitFor(() => expect(sentCodes().at(-1)).toBe('-5'));
    fireEvent.click(screen.getByTitle(RESTART));
    await waitFor(() => expect(sentCodes().at(-1)).toBe('-8'));
    ws.push({ o: true, p: 4, r: true, q: true });
    await waitFor(() => expect(screen.getByTitle('Step over (F6)')).toBeEnabled());
    expect(screen.getByTitle(PAUSE)).toBeDisabled();
    expect(screen.getByText('Subtest restarted.')).toBeInTheDocument(); // kept: only 'Running…' turns back into 'Paused.'
  });

  it('toggles breakpoints (b/r codes, 0-based) and keeps state on a rejection', async () => {
    m.dbg.mockResolvedValueOnce(initOk()).mockResolvedValueOnce({ s: true }).mockResolvedValueOnce({ s: true }).mockResolvedValueOnce({ s: false, m: 'no' }).mockRejectedValueOnce(new Error('e1'));
    const { container } = render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    const gutter = () => container.querySelectorAll('.dbg-bp');
    fireEvent.click(gutter()[1]);
    await waitFor(() => expect(gutter()[1]).toHaveClass('dbg-bp-on'));
    expect(sentCodes()[1]).toBe('b1');
    fireEvent.click(gutter()[1]);
    await waitFor(() => expect(gutter()[1]).not.toHaveClass('dbg-bp-on'));
    expect(sentCodes()[2]).toBe('r1');
    fireEvent.click(gutter()[3]);
    expect(await screen.findByText('no')).toBeInTheDocument();
    expect(gutter()[3]).not.toHaveClass('dbg-bp-on');
    fireEvent.click(gutter()[3]);
    expect(await screen.findByText('e1')).toBeInTheDocument();
  });

  it('a frame from another file loads that file; a failed read still moves the line', async () => {
    m.dbg.mockResolvedValueOnce(initOk({ l: { 'ui/a.sel': [[1]], 'ui/login.sel': [[1], [2]] } }));
    m.readSel.mockResolvedValueOnce('type #u admin\nclick #ok').mockRejectedValueOnce(new Error('404'));
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    FakeWS.all[0].push({ t: 'ui/login.sel', p: 2 });
    await waitFor(() => expect(document.querySelector('.dbg-file')).toHaveTextContent('ui/login.sel'));
    expect(document.querySelector('.dbg-cur')).toHaveTextContent('click #ok');
    FakeWS.all[0].push({ t: 'ui/other.sel', p: 1 });
    await waitFor(() => expect(document.querySelector('.dbg-cur')).toHaveTextContent('type #u admin'));
    expect(m.readSel).toHaveBeenCalledWith('ui/other.sel');
  });

  it('r=false ends the session with a trace link that opens in the viewer, and Back to editor exits', async () => {
    m.dbg.mockResolvedValueOnce(initOk());
    const onOpenTrace = vi.fn();
    const onExit = vi.fn();
    render(<SelDebugger filePath="ui/a.sel" onExit={onExit} onOpenTrace={onOpenTrace} />);
    await screen.findByText('Paused.');
    const ws = FakeWS.all[0];
    ws.push({ r: false, z: '/reports/r1/a-trace.zip' });
    expect(screen.getByText('Debug session completed — see the Reports tab.')).toBeInTheDocument();
    expect(ws.closed).toBe(true);
    fireEvent.click(screen.getByTestId('dbg-trace'));
    expect(onOpenTrace).toHaveBeenCalledWith('/reports/r1/a-trace.zip');
    fireEvent.click(screen.getByText('Back to editor'));
    expect(onExit).toHaveBeenCalled();
  });

  it('without onOpenTrace the trace link is a plain download', async () => {
    m.dbg.mockResolvedValueOnce(initOk());
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    FakeWS.all[0].push({ r: false, z: '/reports/t.zip' });
    const a = screen.getByTestId('dbg-trace');
    expect(a).toHaveAttribute('href', '/reports/t.zip');
    let preventedByApp: boolean | null = null;
    const spy = (e: Event) => {
      preventedByApp = e.defaultPrevented;
      e.preventDefault(); // jsdom cannot navigate
    };
    document.addEventListener('click', spy);
    fireEvent.click(a);
    document.removeEventListener('click', spy);
    expect(preventedByApp).toBe(false);
  });

  it('s=false from the server terminates; Stop terminates locally; unmount after done sends no extra terminate', async () => {
    m.dbg.mockResolvedValue({ s: true });
    m.dbg.mockResolvedValueOnce(initOk());
    const r1 = render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    FakeWS.all[0].push({ s: false });
    expect(screen.getByText('Debug session ended.')).toBeInTheDocument();
    r1.unmount();
    expect(sentCodes().filter((c) => c === '-6')).toHaveLength(0);

    m.dbg.mockResolvedValueOnce(initOk());
    const r2 = render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    fireEvent.click(screen.getByTitle('Stop the debug session'));
    expect(screen.getByText('Stopped.')).toBeInTheDocument();
    expect(sentCodes().filter((c) => c === '-6')).toHaveLength(1);
    r2.unmount();
    expect(sentCodes().filter((c) => c === '-6')).toHaveLength(1);
  });

  it('unmounting a live session terminates it on the server', async () => {
    m.dbg.mockResolvedValue({ s: true });
    m.dbg.mockResolvedValueOnce(initOk());
    const r = render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    r.unmount();
    expect(sentCodes().at(-1)).toBe('-6');
    expect(FakeWS.all[0].closed).toBe(true);
  });

  it('a dropped WebSocket falls back to SSE, which carries frames; a WS that cannot be created goes straight to SSE', async () => {
    m.dbg.mockResolvedValueOnce(initOk());
    const r = render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    act(() => FakeWS.all[0].onclose?.());
    expect(FakeES.all).toHaveLength(1);
    expect(FakeES.all[0].url).toMatch(/^\/sse\?sessionId=/);
    FakeES.all[0].push({ p: 4 });
    expect(document.querySelector('.dbg-cur')).toHaveTextContent('click #go');
    act(() => FakeES.all[0].onerror?.());
    r.unmount();
    expect(FakeES.all[0].closed).toBe(true);

    FakeWS.throwOnCreate = true;
    m.dbg.mockResolvedValueOnce(initOk());
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    await screen.findByText('Paused.');
    expect(FakeES.all).toHaveLength(2);
  });

  it('a failed or rejected init shows the error', async () => {
    m.dbg.mockResolvedValueOnce({ s: false, m: 'Already debugging' });
    const r = render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    expect(await screen.findByText('Already debugging')).toBeInTheDocument();
    expect(document.querySelector('.exec-failed')).toBeTruthy();
    r.unmount();
    m.dbg.mockResolvedValueOnce({ s: false });
    const r2 = render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    expect(await screen.findByText('Could not start the debugger.')).toBeInTheDocument();
    r2.unmount();
    m.dbg.mockRejectedValueOnce(new Error('HTTP 500'));
    render(<SelDebugger filePath="ui/a.sel" onExit={() => {}} />);
    expect(await screen.findByText('HTTP 500')).toBeInTheDocument();
  });
});

describe('<SelRunner>', () => {
  const never = () => new Promise<RunPaused>(() => {});

  it('polls the paused line: paused → Continue, pausing, resuming and running states', async () => {
    vi.useFakeTimers();
    m.playTest.mockReturnValue(never());
    m.pauseEl.mockResolvedValue({});
    const polls: RunPaused[] = [
      { is_paused: true, line: 2 },
      { is_paused: true, line: -1 },
      { is_paused: false, line: 3 },
      { is_paused: false },
      { running: false },
    ];
    m.pausedLine.mockImplementation(async () => polls.shift() ?? {});
    render(<SelRunner filePath="ui/a.sel" code={CODE} onExit={() => {}} />);
    expect(screen.getByText('Starting run…')).toBeInTheDocument();
    expect(m.playTest).toHaveBeenCalledWith('ui/a.sel', '');
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(screen.getByText('Paused at line 2.')).toBeInTheDocument();
    expect(document.querySelector('.dbg-cur')).toHaveTextContent('goto http://x');
    fireEvent.click(screen.getByTitle('Pause / continue on the next element search'));
    expect(m.pauseEl).toHaveBeenCalledWith(false);
    expect(screen.getByText('⏸ Resuming…')).toBeInTheDocument();
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(screen.getByText('⏸ Pausing…')).toBeInTheDocument();
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(screen.getByText('⏸ Resuming…')).toBeInTheDocument();
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(screen.getByText('Running…')).toBeInTheDocument();
    fireEvent.click(screen.getByTitle('Pause / continue on the next element search'));
    expect(m.pauseEl).toHaveBeenLastCalledWith(true);
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    expect(document.querySelector('.dbg-cur')).toBeNull();
  });

  it('a pass reports done once and links to Reports; Back to editor shows when not embedded', async () => {
    m.playTest.mockResolvedValue({});
    m.pausedLine.mockResolvedValue({});
    const onFinished = vi.fn();
    const onExit = vi.fn();
    render(<SelRunner filePath="ui/a.sel" code={CODE} onExit={onExit} onFinished={onFinished} />);
    expect(await screen.findByText('Run complete — see the Reports tab.')).toBeInTheDocument();
    expect(onFinished).toHaveBeenCalledWith(true);
    fireEvent.click(screen.getByText('Open Reports →'));
    expect(window.location.hash).toBe('#/reports');
    fireEvent.click(screen.getByText('Back to editor'));
    expect(onExit).toHaveBeenCalled();
    expect(screen.getByTestId('live')).toHaveTextContent('live-off');
  });

  it('a structured parse/runtime error shows the problem line; a string error and a throw fail the run', async () => {
    m.pausedLine.mockResolvedValue({});
    m.playTest.mockResolvedValueOnce({ error: ['click #x', 4, 'ui/a.sel', 'Element not found'] });
    const onFinished = vi.fn();
    const onExit = vi.fn();
    const r = render(<SelRunner filePath="ui/a.sel" code={CODE} onExit={onExit} onFinished={onFinished} embedded />);
    expect(await screen.findByText('Run failed — Element not found')).toBeInTheDocument();
    expect(screen.getByText('L4')).toBeInTheDocument();
    expect(screen.getByText('ui/a.sel: Element not found')).toBeInTheDocument();
    expect(screen.queryByText('Back to editor')).toBeNull();
    fireEvent.click(screen.getByText('L4'));
    expect(onExit).toHaveBeenCalled();
    expect(onFinished).toHaveBeenCalledWith(false);
    r.unmount();
    m.playTest.mockResolvedValueOnce({ error: ['x', 1] });
    const r2 = render(<SelRunner filePath="ui/a.sel" code={CODE} onExit={() => {}} />);
    expect(await screen.findByText('Run failed — error')).toBeInTheDocument();
    r2.unmount();
    m.playTest.mockResolvedValueOnce({ error: 'Execution already in progress' });
    const r3 = render(<SelRunner filePath="ui/a.sel" code={CODE} onExit={() => {}} />);
    expect(await screen.findByText('Execution already in progress')).toBeInTheDocument();
    r3.unmount();
    m.playTest.mockRejectedValueOnce(new Error('HTTP 502'));
    render(<SelRunner filePath="ui/a.sel" code={CODE} onExit={() => {}} />);
    expect(await screen.findByText('HTTP 502')).toBeInTheDocument();
  });

  it('Stop finishes once (a late result is ignored); Restart reports a failure', async () => {
    vi.useFakeTimers();
    let resolve!: (v: RunPaused) => void;
    m.playTest.mockReturnValue(new Promise((r) => (resolve = r)));
    m.pausedLine.mockResolvedValue({ is_paused: false });
    m.restartSubtest.mockRejectedValue(new Error('not running'));
    m.stopRun.mockResolvedValue({});
    const onFinished = vi.fn();
    render(<SelRunner filePath="ui/a.sel" code={CODE} onExit={() => {}} onFinished={onFinished} />);
    await act(async () => vi.advanceTimersByTimeAsync(1000));
    fireEvent.click(screen.getByTitle('Restart the current subtest'));
    await act(async () => vi.advanceTimersByTimeAsync(0));
    expect(screen.getByText('Restart failed: not running')).toBeInTheDocument();
    fireEvent.click(screen.getByTitle('Stop the run'));
    expect(screen.getByText('Stopped.')).toBeInTheDocument();
    await act(async () => resolve({}));
    expect(onFinished).toHaveBeenCalledTimes(1);
    expect(onFinished).toHaveBeenCalledWith(true);
    expect(screen.getByText('Stopped.')).toBeInTheDocument();
  });
});

describe('<TestCaseEditor>', () => {
  const cases = [
    { name: 'Get item', method: 'GET', url: '/items/1' },
    { url: '/nameless' },
  ];
  beforeEach(() => {
    m.misc.mockResolvedValue({ hooks: ['h1', 2, ''], providers: 'nope' });
  });

  it('lists cases and plays one, showing the result and closing it', async () => {
    m.playApiTest.mockResolvedValueOnce({ status: 'Success', name: 'Get item' }).mockRejectedValueOnce(new Error('boom'));
    render(<TestCaseEditor filePath="api/a.xml" cases={cases} onReload={() => {}} />);
    expect(screen.getByText('2 API test case(s)')).toBeInTheDocument();
    expect(screen.getAllByText('—').length).toBeGreaterThan(0);
    fireEvent.click(screen.getAllByTitle('Run this test as defined')[0]);
    expect(m.playApiTest).toHaveBeenCalledWith('api/a.xml', 'Get item');
    expect(await screen.findByText('Play result')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByText('Play result')).toBeNull();
    fireEvent.click(screen.getAllByTitle('Run this test as defined')[0]);
    expect(await screen.findByText('boom')).toBeInTheDocument();
    fireEvent.click(screen.getAllByTitle('Run this test as defined')[1]); // nameless: ignored
    expect(m.playApiTest).toHaveBeenCalledTimes(2);
  });

  it('external-API files (configType) have no Play', () => {
    render(<TestCaseEditor filePath="x.xml" cases={cases} onReload={() => {}} configType="issuetrackerapi" />);
    expect(screen.queryByTitle('Run this test as defined')).toBeNull();
  });

  it('shows the empty state', () => {
    render(<TestCaseEditor filePath="x.xml" cases={[]} onReload={() => {}} />);
    expect(screen.getByText(/No cases yet/)).toBeInTheDocument();
  });

  it('adds a case through the form; a server error stays on the form', async () => {
    m.addCase.mockRejectedValueOnce(new Error('url required')).mockResolvedValueOnce('ok');
    const onReload = vi.fn();
    render(<TestCaseEditor filePath="api/a.xml" cases={cases} onReload={onReload} configType="executor" />);
    fireEvent.click(screen.getByRole('button', { name: '+ Add case' }));
    expect(screen.getByText('New test case')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'New one' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save case' }));
    expect(await screen.findByText('Save failed: url required')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Save case' }));
    await waitFor(() => expect(onReload).toHaveBeenCalled());
    expect(m.addCase).toHaveBeenLastCalledWith('api/a.xml', expect.objectContaining({ name: 'New one' }), 'executor');
    expect(screen.getByText('2 API test case(s)')).toBeInTheDocument();
  });

  it('edits a case under its original name, plays it from the form, and goes back', async () => {
    m.updateCase.mockResolvedValue('ok');
    m.playApiTest.mockResolvedValue({ status: 'Failed' });
    const onReload = vi.fn();
    render(<TestCaseEditor filePath="api/a.xml" cases={cases} onReload={onReload} />);
    fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[0]);
    expect(screen.getByText('Edit: Get item')).toBeInTheDocument();
    expect(screen.getByLabelText('Name')).toHaveValue('Get item');
    fireEvent.click(screen.getByTitle('Run this test as defined (the last saved version)'));
    expect(await screen.findByText('Play result')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Renamed' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save case' }));
    await waitFor(() => expect(onReload).toHaveBeenCalled());
    expect(m.updateCase).toHaveBeenCalledWith('api/a.xml', 'Get item', expect.objectContaining({ name: 'Renamed' }), undefined);
    fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[1]);
    fireEvent.click(screen.getByRole('button', { name: '← Back to cases' }));
    expect(screen.getByText('2 API test case(s)')).toBeInTheDocument();
  });

  it('delete asks to confirm; cancel keeps it; confirm deletes and reloads; an error is shown', async () => {
    m.deleteCase.mockRejectedValueOnce(new Error('locked')).mockResolvedValueOnce('ok');
    const onReload = vi.fn();
    render(<TestCaseEditor filePath="api/a.xml" cases={cases} onReload={onReload} />);
    fireEvent.click(screen.getAllByRole('button', { name: 'Delete' })[0]);
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('button', { name: 'Confirm' })).toBeNull();
    fireEvent.click(screen.getAllByRole('button', { name: 'Delete' })[0]);
    fireEvent.click(screen.getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('locked')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(onReload).toHaveBeenCalled());
    expect(m.deleteCase).toHaveBeenLastCalledWith('api/a.xml', 'Get item', undefined);
  });

  it('a failing /misc still renders the form', async () => {
    m.misc.mockRejectedValue(new Error('x'));
    render(<TestCaseEditor filePath="a.xml" cases={cases} onReload={() => {}} />);
    await waitFor(() => expect(m.misc).toHaveBeenCalled());
    fireEvent.click(screen.getByRole('button', { name: '+ Add case' }));
    expect(screen.getByLabelText('Name')).toBeInTheDocument();
  });
});

describe('<CodeEditor>', () => {
  it('numbers lines, merges markers per line, and reports edits', () => {
    const onChange = vi.fn();
    const { container } = render(
      <CodeEditor value={'a\nb\nc'} onChange={onChange} markers={[{ line: 2, message: 'bad' }, { line: 2, message: 'worse' }]} />,
    );
    const lns = container.querySelectorAll('.ce-ln');
    expect(lns).toHaveLength(3);
    expect(lns[1]).toHaveClass('ce-ln-err');
    expect(lns[1]).toHaveAttribute('title', 'bad\nworse');
    fireEvent.change(screen.getByLabelText('File contents'), { target: { value: 'x' } });
    expect(onChange).toHaveBeenCalledWith('x');
  });

  it('Tab inserts two spaces (not when read-only); scroll syncs the gutter', () => {
    const raf = vi.fn((cb: FrameRequestCallback) => {
      cb(0);
      return 1;
    });
    vi.stubGlobal('requestAnimationFrame', raf);
    const onChange = vi.fn();
    const { container, rerender } = render(<CodeEditor value={'ab'} onChange={onChange} />);
    const ta = screen.getByLabelText('File contents') as HTMLTextAreaElement;
    ta.setSelectionRange(1, 1);
    fireEvent.keyDown(ta, { key: 'Tab' });
    expect(onChange).toHaveBeenCalledWith('a  b');
    expect(raf).toHaveBeenCalled();
    fireEvent.keyDown(ta, { key: 'a' });
    expect(onChange).toHaveBeenCalledTimes(1);
    ta.scrollTop = 40;
    fireEvent.scroll(ta);
    expect((container.querySelector('.ce-gutter') as HTMLDivElement).scrollTop).toBe(40);
    rerender(<CodeEditor value={'ab'} onChange={onChange} readOnly />);
    fireEvent.keyDown(ta, { key: 'Tab' });
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(ta).toHaveAttribute('readonly');
  });

  it('gotoLine moves the caret to the start of that line', () => {
    const { rerender } = render(<CodeEditor value={'l1\nl2\nl3\nl4'} />);
    rerender(<CodeEditor value={'l1\nl2\nl3\nl4'} gotoLine={3} />);
    const ta = screen.getByLabelText('File contents') as HTMLTextAreaElement;
    expect(ta.selectionStart).toBe(6);
    expect(document.activeElement).toBe(ta);
    rerender(<CodeEditor value={''} gotoLine={null} />);
    expect(screen.getAllByText('1')).toHaveLength(1);
  });
});
