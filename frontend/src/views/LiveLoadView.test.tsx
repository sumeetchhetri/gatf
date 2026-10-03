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
import { describe, it, expect, afterEach } from 'vitest';
import { render, screen, act, cleanup, fireEvent, within } from '@testing-library/react';
import LiveLoadView, { LiveChart } from './LiveLoadView';
import type { LiveSource } from './LiveLoadView';
import type { LiveLoadFrame } from '../api';

class FakeSource implements LiveSource {
  static last: FakeSource | null = null;
  onopen: ((e: Event) => void) | null = null;
  onerror: ((e: Event) => void) | null = null;
  onmessage: ((e: MessageEvent) => void) | null = null;
  listeners: Record<string, ((e: MessageEvent) => void)[]> = {};
  closed = false;
  readyState = 1;
  constructor(public url: string) {
    FakeSource.last = this;
  }
  addEventListener(type: string, l: (e: MessageEvent) => void) {
    (this.listeners[type] ||= []).push(l);
  }
  close() {
    this.closed = true;
  }
  hello(o: unknown) {
    act(() => this.listeners.hello?.forEach((l) => l({ data: JSON.stringify(o) } as MessageEvent)));
  }
  frame(f: LiveLoadFrame) {
    act(() => this.onmessage?.({ data: JSON.stringify(f) } as MessageEvent));
  }
}
const factory = (url: string) => new FakeSource(url);

const base = (seq: number, t: number): LiveLoadFrame => ({
  seq,
  t,
  phase: 'running',
  final: false,
  scenario: 'checkout',
  endpoint: 'POST /checkout',
  tool: 'wperfk',
  startMs: 1000,
  running: true,
  users: 8,
  elapsedS: 1,
  results: [],
});
const fin = (seq: number, t: number): LiveLoadFrame => ({
  ...base(seq, t),
  phase: 'final',
  final: true,
  running: false,
  users: 0,
  results: [{ result: 0, tool: 'wperfk', requests: 4200, rps: 1399.7, avgMs: 2.75, p50Ms: 2.1, p90Ms: 4.4, p99Ms: 9.9, maxMs: 31, transportErrors: 1, httpErrors: 6 }],
});

afterEach(() => {
  cleanup();
  sessionStorage.removeItem('token');
});

describe('Δ195 LiveLoadView', () => {
  it('opens the token-carrying stream, draws thresholds, live users and the final numbers', () => {
    sessionStorage.setItem('token', 'tk');
    render(<LiveLoadView source={factory} />);
    const es = FakeSource.last!;
    expect(es.url).toBe('/loadlive?token=tk');
    es.hello({ seq: 0, thresholds: [{ text: 'p95 < 300ms', metric: 'p95', kind: 'latency', op: '<', limit: 300, limitText: '300ms' }] });
    expect(screen.getByText(/connected/)).toBeTruthy();
    es.frame(base(1, 1000));
    expect(screen.getByText('1 case(s) running')).toBeTruthy();
    const users = screen.getByLabelText('Active users');
    expect(within(users).getByRole('img')).toBeTruthy();
    es.frame(fin(2, 5000));
    const latency = screen.getByLabelText('Latency');
    expect(within(latency).getAllByTestId('slo-line')).toHaveLength(1);
    expect(within(latency).getByText('p95 < 300ms')).toBeTruthy();
    const table = screen.getByLabelText('Final load results');
    for (const v of ['4200', '1399.7', '2.75', '2.1', '4.4', '9.9', '31', '1', '6']) expect(within(table).getAllByText(v).length).toBeGreaterThan(0);
    expect(within(table).getByText('1399.7').getAttribute('title')).toBe('1399.7');
  });

  it('closes the stream on unmount and shows a threshold error', () => {
    const { unmount } = render(<LiveLoadView source={factory} />);
    const es = FakeSource.last!;
    es.hello({ seq: 0, thresholds: [], error: "SLO threshold 'nonsense': expected ..." });
    expect(screen.getByText(/SLO thresholds not drawn/)).toBeTruthy();
    act(() => es.onerror?.(new Event('error')));
    expect(screen.getByText('reconnecting…')).toBeTruthy();
    es.readyState = 2; // the browser gave up (401 / 503)
    act(() => es.onerror?.(new Event('error')));
    expect(screen.getByText(/disconnected/)).toBeTruthy();
    unmount();
    expect(es.closed).toBe(true);
  });

  it('a new run clears the charts', () => {
    const { rerender } = render(<LiveLoadView source={factory} runKey={0} />);
    const es = FakeSource.last!;
    es.hello({ seq: 0, thresholds: [] });
    es.frame(base(1, 1000));
    es.frame(fin(2, 2000));
    expect(screen.getByLabelText('Final load results')).toBeTruthy();
    rerender(<LiveLoadView source={factory} runKey={1} />);
    expect(screen.queryByLabelText('Final load results')).toBeNull();
    expect(FakeSource.last).toBe(es); // same stream: no reconnect, no lost sampling
  });

  it('survives a source that cannot be created (no EventSource)', () => {
    render(
      <LiveLoadView
        source={() => {
          throw new Error('no EventSource');
        }}
      />,
    );
    expect(screen.getByText('reconnecting…')).toBeTruthy();
  });
});

describe('Δ195 LiveChart', () => {
  it('draws one path per series, a legend for two or more, and a hover readout', () => {
    render(
      <LiveChart
        title="Throughput"
        unit="req/s"
        series={[
          { name: 'rps', points: [{ t: 1, v: 10 }, { t: 2, v: 30 }] },
          { name: 'target rps', points: [{ t: 1, v: 20 }, { t: 2, v: 20 }] },
        ]}
        lines={[{ label: 'rps >= 25', value: 25 }]}
      />,
    );
    const fig = screen.getByLabelText('Throughput');
    expect(fig.querySelectorAll('path')).toHaveLength(2);
    expect(within(fig).getByText('target rps')).toBeTruthy();
    expect(within(fig).getAllByTestId('slo-line')).toHaveLength(1);
    const rect = fig.querySelector('rect')!;
    fireEvent.mouseMove(rect, { clientX: 0 });
    expect(within(fig).getByRole('status').textContent).toMatch(/rps 10 · target rps 20/);
    fireEvent.mouseLeave(rect);
    expect(within(fig).queryByRole('status')).toBeNull();
  });

  it('says what it waits for when empty, and still lists the thresholds', () => {
    render(<LiveChart title="Latency" unit="ms" series={[]} lines={[{ label: 'p99 < 1s', value: 1000 }]} />);
    expect(screen.getByText('Shown when a load case ends.')).toBeTruthy();
    expect(screen.getByText('p99 < 1s')).toBeTruthy();
  });
});
