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
// Δ244a (A1): "n of m" beside the find field of the editor's search panel (243b's @codemirror/search). The count runs
// over the whole document (CodeMirror renders only the viewport), and stops at SEARCH_COUNT_CAP so a huge file with a
// one-letter query doesn't freeze the editor: past the cap it reads "9999+".
//  - n is the match the selection is on; when the selection is on no match, the next match after it (the one
//    "next" / Enter goes to), wrapping to the first; "–" when that match lies past the cap.
//  - a regexp's empty matches (`^`, `x*`) count: next / previous / all select them too
//  - no match, an empty query or an invalid regexp: "0 of 0", in the error colour.
import type { EditorState } from '@codemirror/state';
import { ViewPlugin, type EditorView, type ViewUpdate } from '@codemirror/view';
import { getSearchQuery, searchPanelOpen, type SearchQuery } from '@codemirror/search';

export const SEARCH_COUNT_CAP = 9999;

export interface SearchCount {
  current: number; // 1-based; 0 = none (no matches, or the current match lies past the cap)
  total: number; // capped at SEARCH_COUNT_CAP
  capped: boolean; // more than SEARCH_COUNT_CAP matches
}

/** Pure: counts the query's matches in the whole document, up to cap (+1 to know it was passed). */
export function countMatches(state: EditorState, query: SearchQuery, cap = SEARCH_COUNT_CAP): SearchCount {
  if (!query.valid || !query.search) return { current: 0, total: 0, capped: false };
  const sel = state.selection.main;
  let total = 0;
  let exact = 0;
  let after = 0;
  const cur = query.getCursor(state);
  for (let r = cur.next(); !r.done; r = cur.next()) {
    const { from, to } = r.value;
    if (total === cap) return { current: exact || after, total: cap, capped: true };
    total++;
    if (!exact && from === sel.from && to === sel.to) exact = total;
    if (!after && from >= sel.to) after = total;
  }
  if (total === 0) return { current: 0, total: 0, capped: false };
  return { current: exact || after || 1, total, capped: false };
}

/** "n of m", "9999+" past the cap, "–" for an n past the cap. */
export function searchCountText(c: SearchCount): string {
  const m = c.capped ? SEARCH_COUNT_CAP + '+' : String(c.total);
  return (c.current > 0 ? String(c.current) : c.total > 0 ? '–' : '0') + ' of ' + m;
}

function sameQuery(a: SearchQuery, b: SearchQuery) {
  return a.eq(b);
}

/** The editor extension: keeps a `.cm-search-count` span right after the panel's find field. */
export const searchCount = ViewPlugin.fromClass(
  class {
    el: HTMLSpanElement | null = null;
    query: SearchQuery | null = null;
    constructor(readonly view: EditorView) {
      this.sync(true);
    }
    update(u: ViewUpdate) {
      const q = getSearchQuery(u.state);
      const changed = u.docChanged || u.selectionSet || !this.query || !sameQuery(q, this.query) || !this.el?.isConnected;
      this.sync(changed);
    }
    sync(recount: boolean) {
      const view = this.view;
      if (!searchPanelOpen(view.state)) {
        this.el = null;
        this.query = null;
        return;
      }
      const field = view.dom.querySelector<HTMLInputElement>('.cm-panel.cm-search input[name=search]');
      if (!field) {
        // the panel is mounted after the plugins' update in the same cycle: look again once the DOM is written
        view.requestMeasure({ key: this, read: () => null, write: () => { if (view.dom.querySelector('.cm-panel.cm-search')) this.sync(true); } });
        return;
      }
      if (!this.el || !this.el.isConnected) {
        const el = document.createElement('span');
        el.className = 'cm-search-count';
        el.setAttribute('role', 'status');
        el.setAttribute('aria-live', 'polite');
        el.setAttribute('data-testid', 'search-count');
        field.insertAdjacentElement('afterend', el);
        this.el = el;
        recount = true;
      }
      if (!recount) return;
      const q = getSearchQuery(view.state);
      this.query = q;
      const c = countMatches(view.state, q);
      this.el.textContent = searchCountText(c);
      this.el.classList.toggle('cm-search-count-none', c.total === 0);
    }
    destroy() {
      this.el?.remove();
    }
  },
);
