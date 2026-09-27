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
// Δ202: the CodeMirror wiring of editor/* that the pure tests don't reach: insertPickedLine on a live EditorView, and
// seleasyNav's decorations, modifier class and click/dblclick navigation (posAtCoords stubbed: jsdom has no layout).
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { EditorState } from '@codemirror/state';
import { EditorView } from '@codemirror/view';

const m = vi.hoisted(() => ({ resolveRef: vi.fn(), resolveSubtest: vi.fn() }));
vi.mock('../api', async (orig) => {
  const real = await orig<typeof import('../api')>();
  return { ...real, api: { ...real.api, ...m } };
});

import { insertPickedLine } from './pastePick';
import { seleasyNav } from './seleasyNav';

let views: EditorView[] = [];
// jsdom's Range has no layout methods; CodeMirror's mouse-selection handler calls them on a mousedown it handles itself
const rangeProto = Range.prototype as unknown as Record<string, unknown>;
const origRects = rangeProto.getClientRects;
const origBox = rangeProto.getBoundingClientRect;
function mk(doc: string, extensions: Parameters<typeof EditorState.create>[0]['extensions'] = [], head = 0) {
  const parent = document.createElement('div');
  document.body.appendChild(parent);
  const v = new EditorView({ state: EditorState.create({ doc, extensions, selection: { anchor: head } }), parent });
  views.push(v);
  return v;
}
beforeEach(() => {
  rangeProto.getClientRects = () => ({ length: 0, item: () => null, [Symbol.iterator]: [][Symbol.iterator] });
  rangeProto.getBoundingClientRect = () => ({ x: 0, y: 0, top: 0, left: 0, bottom: 0, right: 0, width: 0, height: 0, toJSON: () => ({}) });
  m.resolveRef.mockReset();
  m.resolveSubtest.mockReset();
});
afterEach(() => {
  rangeProto.getClientRects = origRects;
  rangeProto.getBoundingClientRect = origBox;
  vi.restoreAllMocks();
  views.forEach((v) => v.destroy());
  views = [];
  document.body.innerHTML = '';
});

describe('insertPickedLine', () => {
  it('fills a blank line keeping its indent and moves the cursor after it', () => {
    const v = mk('open chrome\n  \nend', [], 13);
    expect(insertPickedLine(v, 'click css@"#go"')).toBe(true);
    expect(v.state.doc.toString()).toBe('open chrome\n  click css@"#go"\nend');
    expect(v.state.selection.main.head).toBe(12 + '  click css@"#go"'.length);
  });
  it('adds a new line after a non-blank one with the same indent', () => {
    const v = mk('\topen chrome', [], 3);
    expect(insertPickedLine(v, 'click #a')).toBe(true);
    expect(v.state.doc.toString()).toBe('\topen chrome\n\tclick #a');
  });
  it('refuses an empty or multi-line pick and leaves the doc alone', () => {
    const v = mk('x');
    expect(insertPickedLine(v, '')).toBe(false);
    expect(insertPickedLine(v, 'a\nb')).toBe(false);
    expect(insertPickedLine(v, 'a b')).toBe(false);
    expect(v.state.doc.toString()).toBe('x');
  });
});

describe('seleasyNav', () => {
  const DOC = 'open chrome\ninclude setup.sel\n@call "doLogin"\nclick #x';
  const setup = (onErr = vi.fn()) => {
    const onNav = vi.fn();
    const v = mk(DOC, [seleasyNav(() => 'ui/a.sel', onNav, onErr)]);
    return { v, onNav, onErr };
  };
  const at = (v: EditorView, line: number) => {
    v.posAtCoords = (() => v.state.doc.line(line).from + 1) as unknown as EditorView['posAtCoords'];
  };
  const fire = (v: EditorView, type: string, init: MouseEventInit = {}) => {
    const e = new MouseEvent(type, { bubbles: true, cancelable: true, clientX: 1, clientY: 1, ...init });
    v.contentDOM.dispatchEvent(e);
    return e;
  };

  it('decorates navigable lines only', () => {
    const { v } = setup();
    const lines = v.contentDOM.querySelectorAll('.cm-line');
    expect(Array.from(lines).map((l) => l.classList.contains('cm-nav-line'))).toEqual([false, true, true, false]);
    v.dispatch({ changes: { from: 0, insert: 'goto https://x.test\n' } });
    expect(v.contentDOM.querySelector('.cm-line')).toHaveClass('cm-nav-line');
  });

  it('holding Ctrl/Cmd adds cm-mod-held; release and blur remove it', () => {
    const { v } = setup();
    window.dispatchEvent(new KeyboardEvent('keydown', { ctrlKey: true }));
    expect(v.dom).toHaveClass('cm-mod-held');
    window.dispatchEvent(new KeyboardEvent('keyup', {}));
    expect(v.dom).not.toHaveClass('cm-mod-held');
    window.dispatchEvent(new KeyboardEvent('keydown', { metaKey: true }));
    window.dispatchEvent(new Event('blur'));
    expect(v.dom).not.toHaveClass('cm-mod-held');
  });

  it('Ctrl+click on an include resolves and navigates; a plain click does nothing', async () => {
    m.resolveRef.mockResolvedValue(['ui/setup.sel']);
    const { v, onNav } = setup();
    at(v, 2);
    fire(v, 'click');
    expect(m.resolveRef).not.toHaveBeenCalled();
    const md = fire(v, 'mousedown', { ctrlKey: true });
    expect(md.defaultPrevented).toBe(true);
    const ck = fire(v, 'click', { ctrlKey: true });
    expect(ck.defaultPrevented).toBe(true);
    await vi.waitFor(() => expect(onNav).toHaveBeenCalledWith('ui/setup.sel'));
    expect(m.resolveRef).toHaveBeenCalledWith('ui/a.sel', 'setup.sel');
  });

  it('double-click on @call navigates to the subtest line; shift/alt+click is left to CodeMirror', async () => {
    m.resolveSubtest.mockResolvedValue(['ui/login.sel', 7]);
    const { v, onNav } = setup();
    at(v, 3);
    fire(v, 'click', { ctrlKey: true, shiftKey: true });
    fire(v, 'click', { metaKey: true, altKey: true });
    expect(m.resolveSubtest).not.toHaveBeenCalled();
    fire(v, 'dblclick');
    await vi.waitFor(() => expect(onNav).toHaveBeenCalledWith('ui/login.sel', 7));
  });

  it('ordinary lines and positions outside the doc are not navigation', async () => {
    const { v, onNav } = setup();
    at(v, 1);
    fire(v, 'mousedown', { ctrlKey: true });
    expect(fire(v, 'click', { ctrlKey: true }).defaultPrevented).toBe(false);
    expect(fire(v, 'dblclick').defaultPrevented).toBe(false);
    v.posAtCoords = (() => null) as unknown as EditorView['posAtCoords'];
    fire(v, 'mousedown', { metaKey: true });
    expect(fire(v, 'click', { metaKey: true }).defaultPrevented).toBe(false);
    await new Promise((r) => setTimeout(r, 0));
    expect(onNav).not.toHaveBeenCalled();
    expect(m.resolveRef).not.toHaveBeenCalled();
    expect(m.resolveSubtest).not.toHaveBeenCalled();
  });

  it('a failed resolve reports through onNavError', async () => {
    m.resolveRef.mockRejectedValue(new Error('HTTP 404'));
    const { v, onErr } = setup();
    at(v, 2);
    fire(v, 'dblclick');
    await vi.waitFor(() => expect(onErr).toHaveBeenCalled());
  });

  it('destroying the view drops the window listeners', () => {
    const { v } = setup();
    const rm = vi.spyOn(window, 'removeEventListener');
    v.destroy();
    views = views.filter((x) => x !== v);
    expect(rm.mock.calls.map((c) => c[0])).toEqual(expect.arrayContaining(['keydown', 'keyup', 'blur']));
    rm.mockRestore();
  });
});
