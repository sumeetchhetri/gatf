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
// Δ202: the Trace Viewer (App): loading a bundle by URL or drop, the tab bar, playback, seeking from Events,
// close, and "Load test this flow" (M17), against trace.zip bundles built in memory.
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { zipSync } from 'fflate';
import App from './App';

const enc = new TextEncoder();
const j = (o: unknown) => enc.encode(JSON.stringify(o));
const nd = (...os: unknown[]) => enc.encode(os.map((o) => JSON.stringify(o)).join('\n') + '\n');
const meta = {
  runId: 'R1', selFile: 'tests/ui/login.sel', browser: 'chrome', protocol: 'cdp', startTs: 1000, endTs: 3000,
  recNetwork: true, recConsole: true, recSnapshots: true, recMetrics: true, recCpu: true, recCoverage: true, recVideo: false,
  truncatedBodies: 2, bytesCaptured: 4096,
};
const harEntry = {
  startedDateTime: new Date(1500).toISOString(), time: 5,
  request: { method: 'GET', url: 'https://x.test/api', httpVersion: 'HTTP/1.1', headers: [] },
  response: { status: 200, statusText: 'OK', httpVersion: 'HTTP/1.1', headers: [], content: { size: 1, mimeType: 'application/json' }, bodySize: 1 },
};
function bundle(over: Record<string, Uint8Array | null> = {}): Uint8Array {
  const files: Record<string, Uint8Array> = {
    'metadata.json': j(meta),
    'events.ndjson': nd(
      { ts: 1100, type: 'lifecycle', name: 'start', detail: null },
      { ts: 2000, type: 'action', name: 'click #go', detail: null },
      { ts: 3000, type: 'lifecycle', name: 'failure', detail: 'boom' },
    ),
    'console.ndjson': nd({ ts: 1200, level: 'log', text: 'hello', url: null, line: null, source: null }),
    'network.har': j({ log: { version: '1.2', creator: { name: 'gatf', version: '1' }, entries: [harEntry] } }),
    'performance.json': j({ samples: [] }),
    'coverage.json': j({ js: [], css: [] }),
    'cpu.cpuprofile': j({ nodes: [], samples: [] }),
  };
  for (const [k, v] of Object.entries(over)) {
    if (v) files[k] = v;
    else delete files[k];
  }
  return zipSync(files);
}

type FetchFn = (url: string, init?: RequestInit) => Promise<Response>;
let fetchImpl: FetchFn;
beforeEach(() => {
  Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:mock'), revokeObjectURL: vi.fn() });
  Element.prototype.scrollIntoView = vi.fn();
  window.history.replaceState(null, '', '/app/');
  vi.stubGlobal('fetch', vi.fn((u: string, i?: RequestInit) => fetchImpl(u, i)));
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

const clock = () => document.querySelector('.tl-controls .tl-time')!.textContent;
const serve = (bytes: Uint8Array) => (fetchImpl = async () => new Response(bytes));

describe('<App> trace viewer', () => {
  it('shows the drop zone with no bundle', () => {
    render(<App />);
    expect(screen.getByText(/Drop a/)).toBeInTheDocument();
  });

  it('loads traceUrl, opens on Events, enables the tabs that have data and shows counts', async () => {
    serve(bundle());
    render(<App traceUrl="/reports/r1/login-trace.zip" />);
    expect(screen.getByText('Loading trace…')).toBeInTheDocument();
    await screen.findByText('login.sel');
    expect(screen.getByText('2 bodies truncated')).toBeInTheDocument();
    expect(screen.getByText('4.0 KB captured')).toBeInTheDocument();
    const tab = (n: string) => screen.getByRole('button', { name: new RegExp('^' + n) });
    expect(tab('Events')).toHaveClass('on');
    expect(tab('Events')).toHaveTextContent('Events3');
    for (const n of ['Network', 'Console', 'Performance', 'Coverage', 'CPU']) expect(tab(n)).toBeEnabled();
    fireEvent.click(tab('Network'));
    expect(screen.getByText('1/1 requests')).toBeInTheDocument();
    fireEvent.click(tab('Console'));
    expect(screen.getByText('1/1 entries')).toBeInTheDocument();
    fireEvent.click(tab('Coverage'));
    fireEvent.click(tab('CPU'));
    expect(screen.getByText('Profile has no attributed samples.')).toBeInTheDocument();
    fireEvent.click(tab('Performance'));
    fireEvent.click(tab('Events'));
    // seek from an event moves the playhead
    fireEvent.click(screen.getByText('click #go'));
    expect(clock()).toBe('+00:01.000');
  });

  it('a trace with no events opens on Network, else Console; empty data disables tabs', async () => {
    serve(bundle({ 'events.ndjson': null, 'cpu.cpuprofile': null, 'coverage.json': null, 'performance.json': null }));
    const { unmount } = render(<App traceUrl="/t.zip" />);
    await screen.findByText('login.sel');
    expect(screen.getByRole('button', { name: /^Network/ })).toHaveClass('on');
    expect(screen.getByRole('button', { name: /^Events/ })).toBeDisabled();
    expect(screen.getByRole('button', { name: /^CPU/ })).toBeDisabled();
    unmount();
    serve(bundle({ 'events.ndjson': null, 'network.har': null }));
    render(<App traceUrl="/t2.zip" />);
    await screen.findByText('login.sel');
    expect(screen.getByRole('button', { name: /^Console/ })).toHaveClass('on');
    expect(screen.queryByText('⚡ Load test this flow')).toBeNull();
  });

  it('reads ?trace= when no traceUrl prop is given', async () => {
    window.history.replaceState(null, '', '/app/?trace=/reports/q.zip');
    const urls: string[] = [];
    fetchImpl = async (u) => {
      urls.push(u);
      return new Response(bundle());
    };
    render(<App />);
    await screen.findByText('login.sel');
    expect(urls).toEqual(['/reports/q.zip']);
  });

  it('a failed fetch shows the error under the drop zone', async () => {
    fetchImpl = async () => new Response('nope', { status: 404 });
    render(<App traceUrl="/missing.zip" />);
    expect(await screen.findByText(/Could not fetch trace at \/missing.zip .*HTTP 404/)).toBeInTheDocument();
  });

  it('a dropped file that is not a zip is reported; Close returns to the drop zone', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const { container } = render(<App />);
    const bad = Object.assign(new File(['x'], 'x.zip'), { arrayBuffer: () => Promise.resolve(new Uint8Array([1, 2, 3]).buffer) });
    fireEvent.drop(container.querySelector('.dropzone')!, { dataTransfer: { files: [bad] } });
    expect(await screen.findByText(/Could not read this file as a GATF trace.zip/)).toBeInTheDocument();
    const good = bundle();
    const ok = Object.assign(new File(['x'], 'ok.zip'), { arrayBuffer: () => Promise.resolve(good.buffer.slice(good.byteOffset, good.byteOffset + good.byteLength)) });
    fireEvent.drop(container.querySelector('.dropzone')!, { dataTransfer: { files: [ok] } });
    await screen.findByText('login.sel');
    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.getByText(/Drop a/)).toBeInTheDocument();
    expect(screen.queryByText(/Could not read/)).toBeNull();
  });

  it('play advances the clock to the end and stops; play again restarts from the start', async () => {
    serve(bundle());
    let now = 0;
    vi.spyOn(performance, 'now').mockImplementation(() => now);
    const frames: FrameRequestCallback[] = [];
    vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) => frames.push(cb));
    vi.stubGlobal('cancelAnimationFrame', () => {});
    render(<App traceUrl="/t.zip" />);
    await screen.findByText('login.sel');
    fireEvent.click(screen.getByTitle('Play'));
    expect(screen.getByTitle('Pause')).toBeInTheDocument();
    await act(async () => {
      now = 500;
      frames.shift()!(0);
    });
    expect(clock()).toBe('+00:00.500');
    await act(async () => {
      now = 5000;
      frames.shift()!(0);
    });
    expect(screen.getByTitle('Play')).toBeInTheDocument();
    expect(clock()).toBe('+00:02.000');
    fireEvent.click(screen.getByTitle('Play'));
    expect(clock()).toBe('+00:00.000');
    fireEvent.click(screen.getByTitle('Pause'));
  });

  it('Load test this flow: hands the saved path to onLoadRun, or says where it was saved, or shows the error', async () => {
    const calls: string[] = [];
    let reply: Response;
    fetchImpl = async (u) => {
      calls.push(u);
      if (u.startsWith('/import')) return reply;
      return new Response(bundle());
    };
    const onLoadRun = vi.fn();
    reply = new Response(JSON.stringify({ savedPath: 'login-load.xml' }));
    const { unmount } = render(<App traceUrl="/t.zip" onLoadRun={onLoadRun} />);
    await screen.findByText('login.sel');
    fireEvent.click(screen.getByText('⚡ Load test this flow'));
    await waitFor(() => expect(onLoadRun).toHaveBeenCalledWith('login-load.xml'));
    expect(calls[1]).toBe('/import?type=flow&save=true&fileName=login-load.xml');
    unmount();

    reply = new Response(JSON.stringify({ savedPath: 'login-load.xml' }));
    const r2 = render(<App traceUrl="/t.zip" />);
    await screen.findByText('login.sel');
    fireEvent.click(screen.getByText('⚡ Load test this flow'));
    expect(await screen.findByText('Saved login-load.xml — run it from Execute (API).')).toBeInTheDocument();
    reply = new Response(JSON.stringify({ error: 'no API requests' }), { status: 400 });
    fireEvent.click(screen.getByText('⚡ Load test this flow'));
    expect(await screen.findByText('Load test not created: no API requests')).toBeInTheDocument();
    r2.unmount();
  });

  it('a failed run served from /reports offers Heal; its proposals go to onHeal', async () => {
    const onHeal = vi.fn();
    fetchImpl = async (u, init) => {
      if (u.startsWith('/record?action=heal')) {
        expect(JSON.parse(String(init?.body))).toEqual({ trace: '/reports/r1/login-trace.zip' });
        return new Response(JSON.stringify({ healId: 'h', file: 'ui/login.sel', proposals: [] }));
      }
      return new Response(bundle());
    };
    render(<App traceUrl="/reports/r1/login-trace.zip" onHeal={onHeal} />);
    fireEvent.click(await screen.findByText('🩹 Heal failed step'));
    await waitFor(() => expect(onHeal).toHaveBeenCalled());
    expect(onHeal.mock.calls[0][0].healId).toBe('h');
  });
});
