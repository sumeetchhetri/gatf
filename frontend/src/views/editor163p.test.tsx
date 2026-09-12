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
// Δ163p: the pure parts of the editor round 2 — problems per line (bug 6), the open-folder memory (bug 3) and Heal /
// Pick folded into the toolbar with an actionable "no failing traced run" (bug 2, Heal). The browser-level behaviour is
// e2e/tests/app-bugfixes-163p.spec.ts.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { selProblems } from './selProblems';
import { hasLegacyCollapsed, initialOpen, loadOpenDirs, saveCollapsed, saveOpenDirs } from './testFilesState';
import { HealBar } from '../components/HealPanel';
import { healStore } from '../editor/heal';

afterEach(() => {
  window.localStorage.clear();
  vi.unstubAllGlobals();
  healStore.set(null);
});

describe('save errors as problems (bug 6)', () => {
  it('one problem per line: messages and javac details deduplicated, column kept', () => {
    const p = selProblems([
      ['?? id@x type "s', 3, 'ui/a.sel', 'Unclosed quote; started at column 13', 13, null],
      ['?? id@x type "s', 3, 'ui/a.sel', 'Unclosed quote; started at column 13', 13, null],
      ['exec int x = "a";', 5, 'ui/a.sel', 'Type mismatch: String cannot be used as int', null, 'Java compile error: incompatible types (generated line 9)\nJava compile error: x (generated line 9)'],
      ['exec int x = "a";', 5, 'ui/a.sel', 'Syntax error in this step: check its quotes, brackets and operators', null, 'Java compile error: incompatible types (generated line 9)\nJava compile error: x (generated line 9)'],
      ['foo()', 7, 'ui/a.sel', 'Unknown name', null, 'Java compile error: cannot find symbol\n  symbol: method foo()\n  location: class X (generated line 12)\nJava compile error: cannot find symbol\n  symbol: method foo()\n  location: class X (generated line 14)'],
      ['', 2, 'lib/b.sel', 'No func/subtest with that name found'],
    ]);
    expect(p).toEqual([
      { file: 'ui/a.sel', line: 3, column: 13, message: 'Unclosed quote; started at column 13', details: null },
      { file: 'ui/a.sel', line: 5, column: null, message: 'Type mismatch: String cannot be used as int · Syntax error in this step: check its quotes, brackets and operators',
        details: 'Java compile error: incompatible types (generated line 9)\nJava compile error: x (generated line 9)' },
      // verifier round: a multi-line javac entry stays whole (it was split and its lines deduplicated into fragments)
      { file: 'ui/a.sel', line: 7, column: null, message: 'Unknown name',
        details: 'Java compile error: cannot find symbol\n  symbol: method foo()\n  location: class X (generated line 12)\nJava compile error: cannot find symbol\n  symbol: method foo()\n  location: class X (generated line 14)' },
      { file: 'lib/b.sel', line: 2, column: null, message: 'No func/subtest with that name found', details: null },
    ]);
  });
  it('the base server shape (4 fields, Windows paths, no line) still reads', () => {
    expect(selProblems([['x', 'n/a', 'ui\\a.sel', 'boom'], [null, 0, null, null]])).toEqual([
      { file: 'ui/a.sel', line: null, column: null, message: 'boom', details: null },
      { file: null, line: null, column: null, message: 'Parse error', details: null },
    ]);
  });
});

describe('open folders (bug 3)', () => {
  it('nothing stored: every folder collapsed', () => {
    expect(loadOpenDirs('c')).toBeNull();
    expect([...initialOpen(null, null, ['api', 'ui', 'ui/lib'])]).toEqual([]);
  });
  it('remembers the open set per config', () => {
    saveOpenDirs('c', new Set(['ui']));
    expect([...loadOpenDirs('c')!]).toEqual(['ui']);
    expect(loadOpenDirs('d')).toBeNull();
    window.localStorage.setItem('gatf.tf.open:x', '{bad');
    expect(loadOpenDirs('x')!.size).toBe(0);
  });
  it("Δ163n's collapsed set migrates: the folders that were open stay open", () => {
    saveCollapsed('m', new Set(['api']));
    expect(hasLegacyCollapsed('m')).toBe(true);
    expect([...initialOpen(null, new Set(['api']), ['api', 'ui', 'ui/lib'])]).toEqual(['ui', 'ui/lib']);
    expect([...initialOpen(new Set(['api']), new Set(['api']), ['api', 'ui'])]).toEqual(['api']); // stored wins
  });
  it('storage that throws is survivable', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('denied'); });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); });
    expect(() => saveOpenDirs('t', new Set(['a']))).not.toThrow();
    expect(loadOpenDirs('t')).toBeNull();
    vi.restoreAllMocks();
  });
});

describe('Heal in the toolbar (bug 2) and the no-run message', () => {
  const json = (v: unknown, status = 200) => new Response(JSON.stringify(v), { status, headers: { 'Content-Type': 'application/json' } });
  it('renders only its button into the toolbar host until there is something to show', async () => {
    const host = document.createElement('span');
    document.body.appendChild(host);
    vi.stubGlobal('fetch', vi.fn(async () => json({ error: 'no failing traced run of a.sel under the reports directory: run it with trace on, then heal' }, 404)));
    const onRun = vi.fn();
    const { container } = render(<HealBar path="a.sel" dirty={false} onApplied={vi.fn()} toolbarHost={host} onRun={onRun} />);
    expect(container.querySelector('.heal-bar')).toBeNull(); // no extra row
    expect(host.textContent).toBe('🩹 Heal');
    fireEvent.click(host.querySelector('button')!);
    expect(await screen.findByTestId('heal-hint')).toBeTruthy(); // actionable: what is needed, and a way to do it
    expect(container.querySelector('.heal-bar')!.textContent).toContain('no failing traced run');
    fireEvent.click(screen.getByText('▶ Run it now'));
    expect(onRun).toHaveBeenCalled();
    expect(container.querySelector('.heal-bar')).toBeNull(); // dismissed with the run
    host.remove();
  });
  it('Run it now is disabled with unsaved edits', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => json({ error: 'no failing traced run of a.sel' }, 404)));
    render(<HealBar path="a.sel" dirty={true} onApplied={vi.fn()} onRun={vi.fn()} />);
    fireEvent.click(screen.getByText('🩹 Heal last failure'));
    expect(((await screen.findByText('▶ Run it now')) as HTMLButtonElement).disabled).toBe(true);
  });
});
