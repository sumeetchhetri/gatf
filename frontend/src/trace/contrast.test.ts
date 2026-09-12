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
// Δ163p (bug 8): every text/background pair of the Trace Viewer reaches WCAG AA, 4.5:1 (3:1 at 24px and up), in the
// dark and the light theme. Computed from the CSS, not eyeballed:
//  - the viewer's classes are read from its components (App.tsx and the tab/stage/timeline components), so a new class
//    is checked without editing this test;
//  - every styles.css rule that styles one of them is resolved per theme (var() tokens, rgba composited over the
//    surface it sits on);
//  - a rule's text colour is checked against its own background, or, when it sets none, against every viewer surface
//    (--bg, --panel, --panel2, --panel3) since it can sit on any of them; a rule's own tinted background is checked
//    against the inherited body text;
//  - inline colours in the components are checked against the surfaces too.
// frontend/src/trace/** itself styles only the rebuilt snapshot DOM (outlines, a placeholder image), with no text.
import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const SRC = resolve(__dirname, '..');
const css = readFileSync(resolve(SRC, 'styles.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
const VIEWER = ['App.tsx', 'components/Dropzone.tsx', 'components/Header.tsx', 'components/Timeline.tsx', 'components/Stage.tsx',
  'components/NetworkTab.tsx', 'components/ConsoleTab.tsx', 'components/PerfTab.tsx', 'components/CoverageTab.tsx',
  'components/CpuTab.tsx', 'components/EventsTab.tsx', 'components/SnapshotPicker.tsx', 'components/TraceChecksPanel.tsx',
  'components/HealPanel.tsx', 'components/A11yPanel.tsx', 'components/Sparkline.tsx'];
const viewerSrc = VIEWER.map((f) => readFileSync(resolve(SRC, f), 'utf8'));

type RGBA = [number, number, number, number];
type Theme = 'dark' | 'light';

function block(sel: RegExp, optional = false): Record<string, string> {
  const m = css.match(sel);
  if (!m && optional) return {};
  if (!m) throw new Error('no token block ' + sel);
  const out: Record<string, string> = {};
  for (const d of m[1].matchAll(/--([\w-]+)\s*:\s*([^;]+);/g)) out[d[1]] = d[2].trim();
  return out;
}
const DARK = block(/:root,\s*:root\[data-theme='dark'\]\s*\{([^}]*)\}/);
const LIGHT = block(/:root\[data-theme='light'\]\s*\{([^}]*)\}/);
// the viewer's own token overrides, in cascade order (the light one is more specific)
const VDARK = block(/\n\.view-viewer,\s*\.app\s*\{([^}]*)\}/, true);
const VLIGHT = block(/:root\[data-theme='light'\] \.view-viewer,\s*:root\[data-theme='light'\] \.app\s*\{([^}]*)\}/, true);
const TOKENS: Record<Theme, Record<string, string>> = { dark: { ...DARK, ...VDARK }, light: { ...DARK, ...LIGHT, ...VDARK, ...VLIGHT } };

function parseColor(v: string, theme: Theme, depth = 0): RGBA | null {
  v = v.trim();
  const vr = v.match(/^var\(--([\w-]+)\s*(?:,\s*(.+))?\)$/);
  if (vr) {
    const t = TOKENS[theme][vr[1]];
    if (t != null && depth < 5) return parseColor(t, theme, depth + 1);
    return vr[2] ? parseColor(vr[2], theme, depth + 1) : null;
  }
  const h = v.match(/^#([0-9a-f]{3,8})$/i);
  if (h) {
    let x = h[1];
    if (x.length === 3 || x.length === 4) x = x.split('').map((c) => c + c).join('');
    const n = (i: number) => parseInt(x.slice(i, i + 2), 16);
    return [n(0), n(2), n(4), x.length === 8 ? n(6) / 255 : 1];
  }
  const r = v.match(/^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:[,\s/]+([\d.]+%?))?\s*\)$/);
  if (r) {
    const a = r[4] == null ? 1 : r[4].endsWith('%') ? parseFloat(r[4]) / 100 : parseFloat(r[4]);
    return [+r[1], +r[2], +r[3], a];
  }
  const mix = v.match(/^color-mix\(in srgb,\s*(.+?)\s+(\d+)%\s*,\s*(.+)\)$/);
  if (mix) {
    const a = parseColor(mix[1], theme, depth + 1);
    const p = +mix[2] / 100;
    if (!a) return null;
    if (mix[3].trim() === 'transparent') return [a[0], a[1], a[2], a[3] * p];
    const b = parseColor(mix[3], theme, depth + 1);
    if (!b) return null;
    return [a[0] * p + b[0] * (1 - p), a[1] * p + b[1] * (1 - p), a[2] * p + b[2] * (1 - p), 1];
  }
  if (v === 'transparent' || v === 'none' || v === 'inherit' || v === 'currentColor' || v === 'initial') return null;
  if (v === '#fff' || v === 'white') return [255, 255, 255, 1];
  if (v === 'black') return [0, 0, 0, 1];
  return null;
}
const over = (c: RGBA, bg: RGBA): RGBA => [c[0] * c[3] + bg[0] * (1 - c[3]), c[1] * c[3] + bg[1] * (1 - c[3]), c[2] * c[3] + bg[2] * (1 - c[3]), 1];
const lum = (c: RGBA) => {
  const f = (x: number) => ((x /= 255) <= 0.03928 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4);
  return 0.2126 * f(c[0]) + 0.7152 * f(c[1]) + 0.0722 * f(c[2]);
};
export const contrast = (a: RGBA, b: RGBA) => {
  const [x, y] = [lum(a), lum(b)].sort((p, q) => q - p);
  return (x + 0.05) / (y + 0.05);
};

/** class names the viewer components use (string literals that are also CSS classes) */
const cssClasses = new Set([...css.matchAll(/\.([a-zA-Z][\w-]*)/g)].map((m) => m[1]));
const viewerClasses = new Set<string>();
for (const s of viewerSrc) for (const m of s.matchAll(/['"`]([^'"`\n]*)['"`]/g)) for (const w of m[1].split(/[\s+]+/)) if (cssClasses.has(w)) viewerClasses.add(w);

interface Rule { sel: string; decl: Record<string, string> }
// the cascade per selector: a later rule with the same selector overrides earlier declarations (as the browser does)
const bySel = new Map<string, Rule>();
for (const m of css.matchAll(/([^{}@;]+)\{([^{}]*)\}/g)) {
  const sel = m[1].trim().replace(/\s+/g, ' ');
  if (sel.startsWith(':root') || /^(from|to|\d+%)$/.test(sel)) continue;
  const r = bySel.get(sel) ?? { sel, decl: {} };
  for (const d of m[2].matchAll(/([\w-]+)\s*:\s*([^;]+)/g)) {
    const k = d[1].trim();
    r.decl[k] = d[2].replace(/!important/, '').trim();
    if (k === 'background') delete r.decl['background-color'];
  }
  bySel.set(sel, r);
}
const rules = [...bySel.values()];
// a selector is the viewer's when its subject (last compound) carries a viewer class
const subjectClasses = (sel: string) =>
  sel.split(',').flatMap((s) => {
    const parts = s.trim().split(/\s*[\s>+~]\s*/);
    return [...parts[parts.length - 1].matchAll(/\.([\w-]+)/g)].map((m) => m[1]);
  });
const viewerRules = rules.filter((r) => subjectClasses(r.sel).some((c) => viewerClasses.has(c)));

const bgOf = (d: Record<string, string>) => {
  const v = d['background-color'] ?? d['background'];
  if (!v || /url\(|gradient\(/.test(v)) return null;
  return v.split(/\s+(?![^(]*\))/).find((p) => /^(#|rgb|var\(|color-mix|white|black)/.test(p)) ?? null;
};
const big = (d: Record<string, string>) => /^(\d+)px$/.test(d['font-size'] ?? '') && parseInt(d['font-size']) >= 24;
const SURFACES = ['bg', 'panel', 'panel2', 'panel3'];

function failures(theme: Theme) {
  const surfaces = SURFACES.map((s) => [s, parseColor(TOKENS[theme][s], theme)!] as const);
  const bad: string[] = [];
  const check = (what: string, fg: RGBA, bg: RGBA, min: number) => {
    const r = contrast(over(fg, bg), bg);
    if (r < min) bad.push(`${theme}: ${what} = ${r.toFixed(2)} < ${min}`);
  };
  for (const r of viewerRules) {
    const min = big(r.decl) ? 3 : 4.5;
    const fgV = r.decl['color'];
    let fg = fgV ? parseColor(fgV, theme) : null;
    const bgV = bgOf(r.decl);
    let bg = bgV ? parseColor(bgV, theme) : null;
    // opacity fades the element's text (inherited --text when it sets none) and its background over what is behind.
    // Disabled controls are exempt (WCAG 1.4.3); svg strokes/fills carry no text.
    const op = r.decl['opacity'] != null ? parseFloat(r.decl['opacity']) : 1;
    if (op < 1 && !/:disabled|\[disabled\]/.test(r.sel) && r.decl['stroke'] == null && r.decl['fill'] == null) {
      const base = fg ?? parseColor(TOKENS[theme]['text'], theme)!;
      fg = [base[0], base[1], base[2], base[3] * op];
      if (bg) bg = [bg[0], bg[1], bg[2], bg[3] * op];
      for (const [sn, s] of surfaces) check(`${r.sel} {opacity:${op}} text over --${sn}`, fg, bg ? over(bg, s) : s, min);
      continue;
    }
    if (fg && bg) {
      for (const [sn, s] of surfaces) check(`${r.sel} {color:${fgV}} on its {background:${bgV}} over --${sn}`, fg, over(bg, s), min);
    } else if (fg) {
      for (const [sn, s] of surfaces) check(`${r.sel} {color:${fgV}} on --${sn}`, fg, s, min);
    } else if (bg && bg[3] < 1) {
      // a tint behind inherited text (row highlights, badges): body text must still read on it
      const text = parseColor(TOKENS[theme]['text'], theme)!;
      for (const [sn, s] of surfaces) check(`--text on ${r.sel} {background:${bgV}} over --${sn}`, text, over(bg, s), min);
    }
  }
  // inline text colours in the components (style={{ … color: … }}; chart series colours are lines, not text)
  for (const s of viewerSrc)
    for (const m of s.matchAll(/style=\{\{[^}]*?(?<![\w-])color\s*:\s*['"](#[0-9a-fA-F]{3,8}|var\(--[\w-]+\))['"]/g)) {
      const fg = parseColor(m[1], theme)!;
      for (const [sn, sf] of surfaces) check(`inline color ${m[1]} on --${sn}`, fg, sf, 4.5);
    }
  return bad;
}

describe('Trace Viewer contrast (Δ163p bug 8)', () => {
  it('reads the viewer from its components and the CSS', () => {
    expect(viewerClasses.size).toBeGreaterThan(60);
    expect(viewerRules.length).toBeGreaterThan(60);
    expect(viewerClasses.has('tl-time') && viewerClasses.has('net-list') && viewerClasses.has('hdr-sub')).toBe(true);
  });
  it('every text/background pair is >= 4.5:1 (3:1 at 24px+) in the dark theme', () => {
    expect(failures('dark')).toEqual([]);
  });
  it('every text/background pair is >= 4.5:1 (3:1 at 24px+) in the light theme', () => {
    expect(failures('light')).toEqual([]);
  });
  it('the arithmetic is WCAG: black/white 21:1, the 4.5 boundary', () => {
    expect(contrast([0, 0, 0, 1], [255, 255, 255, 1])).toBeCloseTo(21, 5);
    expect(contrast([118, 118, 118, 1], [255, 255, 255, 1])).toBeGreaterThan(4.5); // #767676: the classic AA grey
    expect(contrast([119, 119, 119, 1], [255, 255, 255, 1])).toBeLessThan(4.5);
  });
});
