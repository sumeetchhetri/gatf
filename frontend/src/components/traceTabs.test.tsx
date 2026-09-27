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
// Δ202: the Trace Viewer's tabs and controls (Timeline, Network, Console, Events, CPU, Coverage, Dropzone) and the
// debugger's read-only code view, rendered against small in-memory traces.
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import type { Trace, HarEntry } from '../trace/types';
import { Timeline } from './Timeline';
import { NetworkTab } from './NetworkTab';
import { ConsoleTab } from './ConsoleTab';
import { EventsTab } from './EventsTab';
import { CpuTab } from './CpuTab';
import { CoverageTab, Bar } from './CoverageTab';
import { Dropzone } from './Dropzone';
import DebugCodeView from './DebugCodeView';

const enc = new TextEncoder();
const T0 = 1_000_000;

function trace(over: Partial<Trace> = {}): Trace {
  return {
    meta: {} as Trace['meta'],
    events: [],
    console: [],
    snapshots: [],
    har: null,
    perf: null,
    memory: null,
    coverage: null,
    cpuProfile: null,
    files: {},
    videoUrl: null,
    t0: T0,
    t1: T0 + 1000,
    ...over,
  };
}

function entry(url: string, mime: string, over: Partial<HarEntry> & { status?: number; file?: string } = {}): HarEntry {
  const { status = 200, file, ...rest } = over;
  return {
    startedDateTime: new Date(T0).toISOString(),
    time: 12,
    startMs: T0 + 10,
    request: { method: 'GET', url, httpVersion: 'HTTP/1.1', headers: [{ name: 'Accept', value: '*/*' }] },
    response: {
      status,
      statusText: status === 200 ? 'OK' : 'ERR',
      httpVersion: 'HTTP/1.1',
      headers: [],
      content: { size: 2048, mimeType: mime, _file: file },
      bodySize: 2048,
    },
    ...rest,
  };
}
const har = (entries: HarEntry[]) => ({ log: { version: '1.2', creator: { name: 'gatf', version: '5' }, entries } });

// jsdom has no PointerEvent, so fireEvent.pointer* would drop clientX
if (!('PointerEvent' in window)) {
  class PE extends MouseEvent {
    pointerId: number;
    constructor(type: string, init: PointerEventInit = {}) {
      super(type, init);
      this.pointerId = init.pointerId ?? 0;
    }
  }
  Object.assign(window, { PointerEvent: PE });
}

beforeEach(() => {
  // jsdom has no object URLs
  Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:mock'), revokeObjectURL: vi.fn() });
});
afterEach(() => vi.restoreAllMocks());

describe('<Timeline>', () => {
  const tr = trace({
    events: [
      { ts: T0 + 100, type: 'action', name: 'click', detail: null },
      { ts: T0 + 200, type: 'navigation', name: 'nav', detail: null },
      { ts: T0 + 300, type: 'lifecycle', name: 'load', detail: null },
      { ts: T0 + 400, type: 'event', name: null, detail: null },
    ],
    snapshots: [
      { n: 1, ts: T0 + 500, label: 'after click', html: null, screenshot: null },
      { n: 2, ts: T0 + 5000, label: null, html: null, screenshot: null },
    ],
  });

  it('places markers by type, clamps out-of-range snapshots and shows the offsets', () => {
    const { container } = render(<Timeline trace={tr} currentTime={T0 + 250} setCurrentTime={() => {}} playing={false} togglePlay={() => {}} />);
    expect(container.querySelector('.mk-action')).toHaveStyle({ left: '10%' });
    expect(container.querySelector('.tl-mark.mk-nav')).toHaveStyle({ left: '20%' });
    expect(container.querySelector('.tl-mark.mk-life')).toBeTruthy();
    expect(container.querySelector('.tl-mark.mk-other')).toHaveAttribute('title', 'event: ');
    const snaps = container.querySelectorAll('.tl-snap');
    expect(snaps[0]).toHaveAttribute('title', 'snapshot #1 — after click');
    expect(snaps[1]).toHaveStyle({ left: '100%' });
    expect(container.querySelector('.tl-playhead')).toHaveStyle({ left: '25%' });
    expect(screen.getByText('+00:00.250')).toBeInTheDocument();
    expect(screen.getByText('00:01.000')).toBeInTheDocument();
    expect(screen.getByTitle('Play')).toHaveTextContent('▶');
  });

  it('toggles play and seeks on pointer down + drag, not on a move without a press', () => {
    const toggle = vi.fn();
    const seek = vi.fn();
    const { container } = render(<Timeline trace={tr} currentTime={T0} setCurrentTime={seek} playing togglePlay={toggle} />);
    fireEvent.click(screen.getByTitle('Pause'));
    expect(toggle).toHaveBeenCalledOnce();
    const track = container.querySelector('.tl-track') as HTMLDivElement;
    track.getBoundingClientRect = () => ({ left: 100, width: 200, top: 0, height: 10, right: 300, bottom: 10, x: 100, y: 0, toJSON: () => ({}) });
    fireEvent.pointerMove(track, { clientX: 150 });
    expect(seek).not.toHaveBeenCalled();
    fireEvent.pointerDown(track, { clientX: 150, pointerId: 1 });
    expect(seek).toHaveBeenLastCalledWith(T0 + 250, true);
    fireEvent.pointerMove(track, { clientX: 1000 });
    expect(seek).toHaveBeenLastCalledWith(T0 + 1000, true);
    fireEvent.pointerUp(track, { pointerId: 1 });
    fireEvent.pointerMove(track, { clientX: 0 });
    expect(seek).toHaveBeenCalledTimes(2);
  });

  it('a zero-length trace does not divide by zero', () => {
    const { container } = render(
      <Timeline trace={trace({ t1: T0 })} currentTime={T0} setCurrentTime={() => {}} playing={false} togglePlay={() => {}} />,
    );
    expect(container.querySelector('.tl-playhead')).toHaveStyle({ left: '0%' });
  });
});

describe('<NetworkTab>', () => {
  const entries = [
    entry('https://shop.test/', 'text/html; charset=utf-8'),
    entry('https://shop.test/app.js?v=2', 'application/javascript', { status: 304 }),
    entry('https://shop.test/a.css', 'text/css', { status: 404 }),
    entry('https://shop.test/api/items', 'application/json', { status: 500, file: 'resources/j' }),
    entry('https://shop.test/logo.png', 'image/png', { file: 'resources/p.png' }),
    entry('https://cdn.test/f.woff2', 'font/woff2'),
    entry('https://shop.test/r.txt', 'text/plain', { file: 'resources/t', startMs: T0 + 900 }),
    entry('not a url', '', { status: 0, _failed: 'net::ERR_FAILED' }),
    entry('https://shop.test/bad.json', 'application/json', { file: 'resources/bad' }),
    entry('https://shop.test/x.bin', 'application/octet-stream'),
  ];
  const files = {
    'resources/j': enc.encode('{"items":[1]}'),
    'resources/p.png': new Uint8Array([137, 80]),
    'resources/t': enc.encode('hello body'),
    'resources/bad': enc.encode('{not json'),
  };
  const tr = trace({ har: har(entries) as Trace['har'], files });

  it('shows an empty state without HAR entries', () => {
    render(<NetworkTab trace={trace()} currentTime={T0} />);
    expect(screen.getByText('No network data in this trace.')).toBeInTheDocument();
  });

  it('lists every request with type, status class, short URL and future/failed marks', () => {
    const { container } = render(<NetworkTab trace={tr} currentTime={T0 + 500} />);
    expect(screen.getByText('10/10 requests')).toBeInTheDocument();
    const rows = container.querySelectorAll('tbody tr');
    expect(rows).toHaveLength(10);
    expect(rows[0]).toHaveTextContent('shop.test/');
    expect(rows[1]).toHaveTextContent('shop.test/app.js?v=2');
    expect(rows[1].querySelector('.st-3')).toBeTruthy();
    expect(rows[2].querySelector('.st-4')).toBeTruthy();
    expect(rows[3].querySelector('.st-5')).toBeTruthy();
    expect(rows[6]).toHaveClass('future');
    expect(rows[7]).toHaveClass('failed');
    expect(rows[7]).toHaveTextContent('ERR');
    expect(rows[7].querySelector('.st-0')).toBeTruthy();
    expect(Array.from(rows).map((r) => r.children[3].textContent)).toEqual([
      'doc', 'js', 'css', 'json', 'img', 'font', 'text', 'other', 'json', 'other',
    ]);
  });

  it('filters by URL text and by type', () => {
    const { container } = render(<NetworkTab trace={tr} currentTime={T0} />);
    fireEvent.change(screen.getByPlaceholderText('Filter URL…'), { target: { value: 'SHOP.TEST/A' } });
    expect(screen.getByText('3/10 requests')).toBeInTheDocument();
    fireEvent.change(container.querySelector('select')!, { target: { value: 'css' } });
    expect(screen.getByText('1/10 requests')).toBeInTheDocument();
    fireEvent.change(screen.getByPlaceholderText('Filter URL…'), { target: { value: '' } });
    fireEvent.change(container.querySelector('select')!, { target: { value: 'font' } });
    expect(container.querySelectorAll('tbody tr')).toHaveLength(1);
  });

  it('opens the detail: pretty JSON, raw text, image, failed, invalid JSON and uncaptured bodies; ✕ closes it', () => {
    const { container } = render(<NetworkTab trace={tr} currentTime={T0} />);
    const rows = () => container.querySelectorAll('tbody tr');
    fireEvent.click(rows()[3]);
    expect(rows()[3]).toHaveClass('sel');
    expect(container.querySelector('.body-pre')!.textContent).toBe('{\n  "items": [\n    1\n  ]\n}');
    expect(screen.getByText('Request headers')).toBeInTheDocument();
    expect(screen.queryByText('Response headers')).toBeNull();
    expect(screen.getByText('500 ERR')).toBeInTheDocument();
    fireEvent.click(rows()[6]);
    expect(container.querySelector('.body-pre')!.textContent).toBe('hello body');
    fireEvent.click(rows()[4]);
    expect(container.querySelector('img.body-img')).toHaveAttribute('src', 'blob:mock');
    fireEvent.click(rows()[8]);
    expect(container.querySelector('.body-pre')!.textContent).toBe('{not json');
    fireEvent.click(rows()[7]);
    expect(screen.getByText('FAILED — net::ERR_FAILED')).toBeInTheDocument();
    expect(screen.getByText(/body not captured/)).toBeInTheDocument();
    fireEvent.click(screen.getByText('✕'));
    expect(container.querySelector('.net-detail')).toBeNull();
  });

  it('a body path with no bytes in the bundle says it is not decodable', () => {
    const t2 = trace({ har: har([entry('https://x.test/', 'text/html', { file: 'resources/missing' })]) as Trace['har'] });
    const { container } = render(<NetworkTab trace={t2} currentTime={T0} />);
    fireEvent.click(container.querySelector('tbody tr')!);
    expect(screen.getByText('body captured but not decodable as text')).toBeInTheDocument();
  });
});

describe('<ConsoleTab>', () => {
  const rows = [
    { ts: T0 + 1, level: 'SEVERE', text: 'Boom failed', url: 'https://x.test/js/app.js', line: 12, source: null },
    { ts: T0 + 2, level: 'warning', text: 'careful', url: null, line: null, source: null },
    { ts: T0 + 3, level: 'info', text: null, url: 'https://x.test/', line: null, source: null },
    { ts: T0 + 900, level: 'verbose', text: 'trace me', url: 'weird/path/x.js', line: 3, source: null },
  ];
  it('shows an empty state', () => {
    render(<ConsoleTab trace={trace()} currentTime={T0} />);
    expect(screen.getByText('No console entries in this trace.')).toBeInTheDocument();
  });
  it('classifies levels, shortens sources and filters by level and text', () => {
    const { container } = render(<ConsoleTab trace={trace({ console: rows })} currentTime={T0 + 10} />);
    const r = container.querySelectorAll('.console-row');
    expect(r[0]).toHaveClass('lv-err');
    expect(r[0]).toHaveTextContent('app.js:12');
    expect(r[1]).toHaveClass('lv-warn');
    expect(r[2]).toHaveClass('lv-info');
    expect(r[2]).toHaveTextContent('x.test');
    expect(r[3]).toHaveClass('lv-dbg', 'future');
    expect(r[3]).toHaveTextContent('x.js:3');
    fireEvent.change(container.querySelector('select')!, { target: { value: 'lv-err' } });
    expect(screen.getByText('1/4 entries')).toBeInTheDocument();
    fireEvent.change(container.querySelector('select')!, { target: { value: 'all' } });
    fireEvent.change(screen.getByPlaceholderText('Filter text…'), { target: { value: 'CARE' } });
    expect(container.querySelectorAll('.console-row')).toHaveLength(1);
  });
});

describe('<EventsTab>', () => {
  it('shows an empty state', () => {
    render(<EventsTab trace={trace()} currentTime={T0} onSeek={() => {}} />);
    expect(screen.getByText('No events in this trace.')).toBeInTheDocument();
  });
  it('seeks to the event, or to the later of the event and its action before-snapshot', () => {
    const onSeek = vi.fn();
    const tr = trace({
      events: [
        { ts: T0 + 100, type: 'action', name: 'click #a', detail: 'css=#a', a: 1 },
        { ts: T0 + 200, type: 'navigation', name: 'go', detail: null },
        { ts: T0 + 300, type: 'snapshot', name: 's', detail: null, a: 9 },
        { ts: T0 + 400, type: 'lifecycle', name: 'l', detail: null },
        { ts: T0 + 500, type: 'other', name: 'o', detail: null },
      ],
      snapshots: [
        { n: 1, ts: T0 + 150, label: null, html: null, screenshot: null, action: 1, phase: 'before' },
        { n: 2, ts: T0 + 90, label: null, html: null, screenshot: null, action: 1, phase: 'before' },
        { n: 3, ts: T0 + 160, label: null, html: null, screenshot: null, action: 1, phase: 'after' },
      ],
    });
    const { container } = render(<EventsTab trace={tr} currentTime={T0 + 250} onSeek={onSeek} />);
    const rows = container.querySelectorAll('.event-row');
    expect(rows[0]).toHaveClass('ev-action');
    expect(rows[0]).toHaveAttribute('title', 'Seek to this action (DOM before/after)');
    expect(rows[0].querySelector('.e-snap')).toBeTruthy();
    expect(rows[0]).toHaveTextContent('css=#a');
    expect(rows[1]).toHaveClass('ev-nav');
    expect(rows[2]).toHaveClass('ev-snap', 'future');
    expect(rows[2]).toHaveAttribute('title', 'Seek to this event');
    expect(rows[3]).toHaveClass('ev-life');
    expect(rows[4]).toHaveClass('ev-other');
    fireEvent.click(rows[0]);
    expect(onSeek).toHaveBeenLastCalledWith(T0 + 150);
    fireEvent.click(rows[1]);
    expect(onSeek).toHaveBeenLastCalledWith(T0 + 200);
  });
});

describe('<CpuTab>', () => {
  it('shows an empty state without a profile', () => {
    render(<CpuTab trace={trace()} />);
    expect(screen.getByText('No CPU profile in this trace.')).toBeInTheDocument();
  });
  it('ranks functions by self samples with labels, share and a download link', () => {
    const cpuProfile = {
      nodes: [
        { id: 1, callFrame: { functionName: '', url: 'https://x.test/js/app.js', lineNumber: 9 }, hitCount: 3 },
        { id: 2, callFrame: { functionName: 'work', url: '' }, hitCount: 7 },
        { id: 3, callFrame: { functionName: 'idle', url: 'not a url' }, hitCount: 0 },
        { id: 4, callFrame: { functionName: 'bad', url: '::::' } },
      ],
      samples: new Array(20).fill(1),
      startTime: 0,
      endTime: 1_500_000,
    };
    const { container } = render(<CpuTab trace={trace({ cpuProfile, files: { 'cpu.cpuprofile': new Uint8Array([1]) } })} />);
    const rows = container.querySelectorAll('tbody tr');
    expect(rows).toHaveLength(2);
    expect(rows[0]).toHaveTextContent('work');
    expect(rows[0]).toHaveTextContent('35.0%');
    expect(rows[1]).toHaveTextContent('(anonymous) · app.js:10');
    expect(screen.getByText('1.50 s')).toBeInTheDocument();
    expect(screen.getByText('Download .cpuprofile')).toHaveAttribute('href', 'blob:mock');
  });
  it('a profile without nodes or samples says so', () => {
    render(<CpuTab trace={trace({ cpuProfile: {} })} />);
    expect(screen.getByText('Profile has no attributed samples.')).toBeInTheDocument();
    expect(screen.queryByText('Download .cpuprofile')).toBeNull();
  });
  it('a node URL that is not parseable falls back to the raw URL', () => {
    const cpuProfile = { nodes: [{ id: 1, callFrame: { functionName: 'f', url: 'eval at x' }, hitCount: 1 }], samples: [] };
    const { container } = render(<CpuTab trace={trace({ cpuProfile })} />);
    expect(container.querySelector('tbody tr')).toHaveTextContent('f · eval at x');
    expect(container.querySelector('tbody tr')).toHaveTextContent('0.0%');
  });
});

describe('<CoverageTab>', () => {
  it('shows an empty state', () => {
    render(<CoverageTab trace={trace()} />);
    expect(screen.getByText('No coverage data in this trace.')).toBeInTheDocument();
  });
  it('renders JS and CSS tables, and "none" for an empty side', () => {
    const coverage = {
      js: [
        {
          scriptId: '1',
          url: 'https://x.test/app.js',
          functions: [{ functionName: 'f', isBlockCoverage: false, ranges: [{ startOffset: 0, endOffset: 100, count: 1 }, { startOffset: 50, endOffset: 200, count: 0 }] }],
        },
      ],
      css: [],
    };
    const { container } = render(<CoverageTab trace={trace({ coverage } as never)} />);
    expect(screen.getByText(/JavaScript — 50% of/)).toBeInTheDocument();
    expect(container.querySelector('.cov-table')).toHaveTextContent('app.js');
    expect(screen.getByText('none')).toBeInTheDocument();
  });
  it('Bar clamps to 0..100', () => {
    const { container, rerender } = render(<Bar pct={140} />);
    expect(container.querySelector('.cov-bar-fill')).toHaveStyle({ width: '100%' });
    rerender(<Bar pct={-5} />);
    expect(container.querySelector('.cov-bar-txt')).toHaveTextContent('0%');
  });
});

describe('<Dropzone>', () => {
  const zip = () => Object.assign(new File(['PK'], 'run-trace.zip'), { arrayBuffer: () => Promise.resolve(new Uint8Array([80, 75]).buffer) });
  it('reads a dropped file, toggles the hover state, and shows an error', async () => {
    const onBytes = vi.fn();
    const { container } = render(<Dropzone onBytes={onBytes} error="Not a trace zip" />);
    const dz = container.querySelector('.dropzone')!;
    fireEvent.dragOver(dz);
    expect(dz).toHaveClass('over');
    fireEvent.dragLeave(dz);
    expect(dz).not.toHaveClass('over');
    fireEvent.drop(dz, { dataTransfer: { files: [zip()] } });
    await waitFor(() => expect(onBytes).toHaveBeenCalled());
    expect(Array.from(onBytes.mock.calls[0][0] as Uint8Array)).toEqual([80, 75]);
    expect(onBytes.mock.calls[0][1]).toBe('run-trace.zip');
    expect(screen.getByText('Not a trace zip')).toBeInTheDocument();
  });
  it('a click opens the picker, and a chosen file is read; an empty drop is ignored', async () => {
    const onBytes = vi.fn();
    const { container } = render(<Dropzone onBytes={onBytes} error={null} />);
    const input = container.querySelector('input[type=file]') as HTMLInputElement;
    const click = vi.spyOn(input, 'click');
    fireEvent.click(container.querySelector('.dropzone')!);
    expect(click).toHaveBeenCalled();
    fireEvent.drop(container.querySelector('.dropzone')!, { dataTransfer: { files: [] } });
    fireEvent.change(input, { target: { files: [zip()] } });
    await waitFor(() => expect(onBytes).toHaveBeenCalledTimes(1));
    expect(container.querySelector('.dz-error')).toBeNull();
  });
});

describe('<DebugCodeView>', () => {
  beforeEach(() => {
    Element.prototype.scrollIntoView = vi.fn();
  });
  it('numbers lines, marks the current one and only lets debuggable lines take breakpoints', () => {
    const toggle = vi.fn();
    const { container } = render(
      <DebugCodeView code={'open chrome\n\ngoto x'} currentLine={3} breakpoints={new Set([1])} debuggableLines={new Set([1, 3])} onToggleBreakpoint={toggle} />,
    );
    const lines = container.querySelectorAll('.dbg-line');
    expect(lines).toHaveLength(3);
    expect(lines[2]).toHaveClass('dbg-cur');
    expect(lines[0].querySelector('.dbg-bp')).toHaveClass('dbg-bp-on');
    expect(lines[0].querySelector('.dbg-bp')).toHaveAttribute('title', 'Remove breakpoint');
    expect(lines[2].querySelector('.dbg-bp')).toHaveAttribute('title', 'Add breakpoint');
    expect(lines[1].querySelector('.dbg-txt')!.textContent).toBe(' ');
    fireEvent.click(lines[1].querySelector('.dbg-bp')!);
    expect(toggle).not.toHaveBeenCalled();
    fireEvent.click(lines[2].querySelector('.dbg-bp')!);
    expect(toggle).toHaveBeenCalledWith(3);
    expect(Element.prototype.scrollIntoView).toHaveBeenCalled();
  });
  it('null or empty debuggable lines allow every line; showBreakpoints=false hides the gutter', () => {
    const toggle = vi.fn();
    const { container, rerender } = render(
      <DebugCodeView code={'a\nb'} currentLine={null} breakpoints={new Set()} debuggableLines={null} onToggleBreakpoint={toggle} />,
    );
    fireEvent.click(container.querySelectorAll('.dbg-bp')[1]);
    expect(toggle).toHaveBeenCalledWith(2);
    rerender(<DebugCodeView code={'a\nb'} currentLine={null} breakpoints={new Set()} debuggableLines={new Set()} onToggleBreakpoint={toggle} />);
    expect(container.querySelectorAll('.dbg-bp-able')).toHaveLength(2);
    rerender(<DebugCodeView code={'a'} currentLine={1} breakpoints={new Set()} debuggableLines={null} onToggleBreakpoint={toggle} showBreakpoints={false} />);
    expect(container.querySelector('.dbg-bp')).toBeNull();
  });
});
