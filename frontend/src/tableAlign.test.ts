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
/**
 * 6.0.x: every table's header label sits over its values. For each <table> in the SPA, each header cell must carry
 * the same alignment classes (any class that sets text-align in styles.css, such as `num`) as the body cells of its
 * column, and each such class must have a rule that beats `.grid-table th`.
 */
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import ts from 'typescript';
import { describe, expect, it } from 'vitest';

const SRC = join(__dirname);
const css = readFileSync(join(SRC, 'styles.css'), 'utf8');

/** Classes that set text-align on their own (`.x { … text-align … }` or `.a .x, .x { … }`). */
const ALIGN = new Set<string>();
for (const m of css.matchAll(/([^{}]+)\{([^}]*)\}/g)) {
  if (!/text-align/.test(m[2])) continue;
  for (const sel of m[1].split(',')) {
    const s = sel.trim().match(/^\.([\w-]+)$/);
    if (s) ALIGN.add(s[1]);
  }
}

/** Tables whose cells are built in loops or helpers, so the source can't be paired column by column. */
const UNCHECKED: Record<string, string> = {
  'components/PerfTab.tsx#0': 'value columns come from PAGE_COLS.map on both sides, one class each',
  'views/LiveLoadView.tsx#0': 'number cells come from the cell() helper, which is always `num`, like its headers',
};

function files(d: string, out: string[] = []): string[] {
  for (const f of readdirSync(d)) {
    const p = join(d, f);
    if (statSync(p).isDirectory()) files(p, out);
    else if (p.endsWith('.tsx') && !p.includes('.test.')) out.push(p);
  }
  return out;
}

type El = ts.JsxElement | ts.JsxSelfClosingElement;
const open = (n: El) => (ts.isJsxElement(n) ? n.openingElement : n);
const tagOf = (n: El) => open(n).tagName.getText();
function attr(n: El, name: string): ts.JsxAttribute | undefined {
  return open(n).attributes.properties.find((a): a is ts.JsxAttribute => ts.isJsxAttribute(a) && a.name.getText() === name);
}
/** Alignment classes named in the string literals of className. */
function alignOf(n: El): string {
  const a = attr(n, 'className');
  if (!a?.initializer) return '';
  const words = new Set<string>();
  (function v(x: ts.Node) {
    if (ts.isStringLiteral(x) || ts.isNoSubstitutionTemplateLiteral(x) || ts.isJsxText(x)) x.text.split(/\s+/).forEach((w) => words.add(w));
    x.forEachChild(v);
  })(a.initializer);
  return [...words].filter((w) => ALIGN.has(w)).sort().join(' ');
}
function find(root: ts.Node, tag: string): El[] {
  const out: El[] = [];
  root.forEachChild(function v(c) {
    if (ts.isJsxElement(c) || ts.isJsxSelfClosingElement(c)) {
      const t = tagOf(c);
      if (t === tag) return void out.push(c);
      if (t === 'table') return; // a nested table is checked on its own
    }
    c.forEachChild(v);
  });
  return out;
}

interface Table { key: string; where: string; head: El[]; rows: El[][] }
function tables(): Table[] {
  const out: Table[] = [];
  for (const f of files(SRC)) {
    const sf = ts.createSourceFile(f, readFileSync(f, 'utf8'), ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);
    const rel = f.slice(SRC.length + 1).replace(/\\/g, '/');
    let i = 0;
    (function v(n: ts.Node) {
      if (ts.isJsxElement(n) && tagOf(n) === 'table') {
        const rows = find(n, 'tr').map((r) => find(r, 'td')).filter((r) => r.length > 0);
        out.push({ key: `${rel}#${i++}`, where: `${rel}:${sf.getLineAndCharacterOfPosition(n.getStart()).line + 1}`, head: find(n, 'th'), rows });
      }
      n.forEachChild(v);
    })(sf);
  }
  return out;
}

describe('table header alignment (6.0.x)', () => {
  const all = tables();

  it('finds the SPA tables', () => {
    expect(ALIGN.has('num')).toBe(true);
    expect(all.filter((t) => t.head.length > 0).length).toBeGreaterThan(35);
  });

  it('every header cell carries the alignment classes of its column', () => {
    const bad: string[] = [];
    let compared = 0;
    for (const t of all) {
      if (t.head.length === 0 || t.key in UNCHECKED) continue;
      const head = t.head.map(alignOf);
      const rows = t.rows.filter((r) => !r.some((c) => attr(c, 'colSpan')));
      const paired = rows.filter((r) => r.length === head.length);
      if (paired.length === 0) {
        bad.push(`${t.where} (${t.key}): no body row pairs with the ${head.length} headers; add it to UNCHECKED with a reason`);
        continue;
      }
      for (const r of paired)
        r.forEach((c, i) => {
          compared++;
          const want = alignOf(c);
          if (want !== head[i]) bad.push(`${t.where}: column ${i + 1} header '${head[i] || 'left'}' but cells '${want || 'left'}'`);
        });
    }
    expect(bad).toEqual([]);
    expect(compared).toBeGreaterThan(150);
  });

  it('the unchecked list names tables that still exist', () => {
    const keys = new Set(all.map((t) => t.key));
    expect(Object.keys(UNCHECKED).filter((k) => !keys.has(k))).toEqual([]);
  });

  it('each alignment class used on a header beats `.grid-table th`', () => {
    const used = new Set(all.flatMap((t) => t.head.map(alignOf)).flatMap((s) => s.split(' ')).filter(Boolean));
    expect(used.has('num')).toBe(true);
    for (const c of used) expect(css, c).toMatch(new RegExp(`(table th\\.${c}\\b|\\.grid-table \\.${c}\\b)`));
    // and the tables without a class of their own get left-aligned labels, not the browser's centred ones
    expect(css).toMatch(/(^|\n)th \{ text-align: left; \}/);
  });
});
