#!/usr/bin/env node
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
// Δ229 (D-15, 2026-11-27): releases are numbered X.Y, so the unreleased three-part 6.0 ("6.0" + ".0") is 6.0. This is the mechanical rename,
// run on the merged Tier 6 tree after every other delta (TIER6.md merge order); idempotent, so a second run changes
// nothing. Dependency-free; byte-preserving (CRLF files stay CRLF, UTF-8 is untouched).
//
//   node tools/release/x0-rename.mjs              rename, regenerate docs/reference (GenDocs), then --check
//   node tools/release/x0-rename.mjs --dry-run    list what would change (-v: every line), write nothing
//   node tools/release/x0-rename.mjs --check      exit 1 if anything outside history still uses the three-part spelling
//   options: --root <dir> (default: this repository), --no-gen (skip GenDocs), -v / --verbose
//
// What it changes: every three-part 6.0 (FROM below) in tracked and untracked-but-not-ignored text files, except
//   - history: docs/release-notes/tier-*, docs/deltas/, website/versioned_docs/version-<=5.x>/, and the 5.x sections
//     of any release-notes file (a heading that names only versions below 6 freezes its section);
//   - lockfiles (their three-part 6.0s are third-party packages);
//   - vscode-extension/package.json: VS Code needs semver, so the extension manifest keeps three parts (the
//     release workflow packages tag X.Y as version X.Y.0; the asset is still seleasy-6.0.vsix);
//   - someone else's version (see thirdParty: a non-gatf Maven coordinate or *.version property, a ^ ~ = @ range or
//     pin, a name:tag of a non-gatf image), e.g. a dependency Δ238 bumps; each is listed as "kept" for review;
//   - the fix patch's name (FROM + "-fix2", history); longer numbers (16.x.x, FROM + ".1") never match;
//   - docs/reference/** (GenDocs output): regenerated from the renamed pom instead of text-edited.
// It also renames the feature-matrix fragment map.d/<FROM>.json to map.d/6.0.json (git add -A records the move).
import { execFileSync } from 'node:child_process';
import { existsSync, readdirSync, readFileSync, renameSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

export const FROM = ['6', '0', '0'].join('.'); // spelled out: this file never matches its own --check
export const TO = '6.0';

/** Paths never edited (repo-relative, "/"-separated). */
export const SKIP = [
  /^docs\/release-notes\/tier-/, // shipped tier release notes: history
  /^docs\/deltas\//, // delta mds: history
  /^website\/versioned_docs\/version-[0-5]\./, // the 5.0 docs snapshot (git-ignored; built from the 5.0.x tag)
  /(^|\/)(package-lock\.json|npm-shrinkwrap\.json|yarn\.lock|pnpm-lock\.yaml)$/, // lockfiles: third-party versions
  /^vscode-extension\/package\.json$/, // VS Code needs semver: the manifest keeps three parts on purpose
  /(^|\/)(node_modules|target|\.git)\//,
];
/** GenDocs output: regenerated, never text-edited (but --check looks at it). */
export const GENERATED = /^docs\/reference\//;
const RELEASE_NOTES = /(^|\/)release-notes[^/]*\.md$|(^|\/)release-notes\/[^/]+\.md$/;
const BINARY_EXT = /\.(png|jpe?g|gif|ico|webp|woff2?|ttf|eot|jar|zip|gz|tgz|vsix|class|pdf|mp4|webm|har)$/i;

/** FROM, not part of a longer number (16.x.x, FROM.1, a 01 patch) and not the fix patch's name (FROM-fix2). */
const VERSION = /(?<![\d.])6\.0\.0(?!\d|\.\d|-fix)/g;
const MAP_FROM = `tools/feature-matrix/map.d/${FROM}.json`;
const MAP_TO = 'tools/feature-matrix/map.d/6.0.json';

export function skipped(path) {
  return SKIP.some((re) => re.test(path));
}

const GATF_ID = /^gatf(-[\w-]+)?$/;

/** Pure: why the match at {@code at} is someone else's version (kept, and listed for review), or null for GATF's own:
 *  - the <version> of a Maven coordinate whose artifactId (anywhere in its <dependency>/<parent>/<plugin> block, so
 *    before or after the version) is not gatf-*; no artifactId in the block = a docs snippet = GATF's;
 *  - a Maven property other than gatf's (<jackson.version>…</jackson.version>);
 *  - a dependency range or pin (^, ~, =, ==, >=, <=, @, @v): package.json, pip, actions, npm specs;
 *  - an image or package tag (name:<FROM>, FROM node:<FROM>) whose name is not gatf-* (gatf-bin:… is GATF's). */
export function thirdParty(text, at) {
  const before = text.slice(Math.max(0, at - 2000), at);
  if (/<version>\s*$/.test(before)) {
    const open = [...before.matchAll(/<(dependency|parent|plugin|extension|project)\b[^>]*>/g)].pop();
    const start = open ? at - before.length + open.index : Math.max(0, at - 400);
    const rest = text.slice(at, at + 2000);
    const close = /<\/(dependency|parent|plugin|extension)>|<(dependency|parent|plugin|extension|dependencies|build|properties)\b/.exec(rest);
    const block = text.slice(start, at + (close ? close.index : Math.min(rest.length, 400)));
    const ids = [...block.matchAll(/<artifactId>\s*([^<\s]+)\s*<\/artifactId>/g)].map((m) => m[1]);
    return ids.length && !ids.some((id) => GATF_ID.test(id)) ? `Maven coordinate of ${ids[ids.length - 1]}` : null;
  }
  const prop = /<([\w.-]+)>\s*$/.exec(before);
  if (prop && /version$/i.test(prop[1]) && !/^gatf/i.test(prop[1])) return `property <${prop[1]}>`;
  // not a bare > or <: that ends an HTML/XML tag (<li>, <b>)
  if (/(\^|~|==?|[<>]=|@v?)$/.test(before)) return `range or pin "${before.slice(-3).trim()}…"`;
  const tag = /([\w./-]+):$/.exec(before);
  if (tag && !GATF_ID.test(tag[1].split('/').pop())) return `tag of ${tag[1]}`;
  return null;
}

/** Pure: the frozen line ranges of a release-notes file: a heading that names versions, all below 6, freezes the
 *  lines up to the next heading of the same or a higher level. Returns a Set of 0-based line numbers. */
export function frozenLines(lines) {
  const frozen = new Set();
  let level = 0; // >0 while inside a frozen section
  lines.forEach((line, i) => {
    const h = /^(#{1,6})\s+(.*)$/.exec(line.replace(/\r$/, ''));
    if (h) {
      const lv = h[1].length;
      if (level && lv <= level) level = 0;
      if (!level) {
        const majors = [...h[2].matchAll(/(?<![\d.])(\d+)\.\d+(?:\.\d+)?(?![\d.]*\d)/g)].map((m) => Number(m[1]));
        if (majors.length && majors.every((m) => m < 6)) level = lv;
      }
    }
    if (level) frozen.add(i);
  });
  return frozen;
}

/** Pure: [newText, count, changedLineNumbers(1-based), keptThirdParty] for one file's text (latin1-decoded bytes). */
export function renameText(path, text) {
  if (skipped(path) || GENERATED.test(path)) return [text, 0, [], []];
  const lines = text.split('\n');
  const frozen = RELEASE_NOTES.test(path) ? frozenLines(lines) : new Set();
  let n = 0;
  const changed = [];
  const kept = [];
  let offset = 0;
  const out = lines.map((line, i) => {
    const start = offset;
    offset += line.length + 1;
    if (frozen.has(i)) return line;
    let hit = false;
    const next = line.replace(VERSION, (m, at) => {
      const why = thirdParty(text, start + at);
      if (why) {
        kept.push(`${path}:${i + 1}: kept (${why}): ${Buffer.from(line, 'latin1').toString('utf8').trim().slice(0, 120)}`);
        return m;
      }
      n++;
      hit = true;
      return TO;
    });
    if (hit) changed.push(i + 1);
    return next;
  });
  return [out.join('\n'), n, changed, kept];
}

/** Pure: every remaining FROM outside history (generated docs included), as "path:line: text". */
export function leftovers(path, text) {
  if (skipped(path)) return [];
  const lines = text.split('\n');
  const frozen = RELEASE_NOTES.test(path) ? frozenLines(lines) : new Set();
  const res = [];
  let offset = 0;
  lines.forEach((line, i) => {
    const start = offset;
    offset += line.length + 1;
    if (frozen.has(i)) return;
    for (const m of line.matchAll(VERSION)) {
      if (!thirdParty(text, start + m.index)) {
        res.push(`${path}:${i + 1}: ${Buffer.from(line, 'latin1').toString('utf8').trim().slice(0, 140)}`);
        break;
      }
    }
  });
  return res;
}

function listFiles(root) {
  try {
    const out = execFileSync('git', ['-C', root, 'ls-files', '-co', '--exclude-standard', '-z'], {
      stdio: ['ignore', 'pipe', 'ignore'],
      maxBuffer: 1 << 28,
    }).toString('utf8');
    return out.split('\0').filter(Boolean);
  } catch {
    const res = [];
    const walk = (d) => {
      for (const e of readdirSync(d, { withFileTypes: true })) {
        const p = join(d, e.name);
        const rel = relative(root, p).split(sep).join('/');
        if (e.isDirectory()) {
          if (!['node_modules', 'target', '.git'].includes(e.name)) walk(p);
        } else if (e.isFile()) res.push(rel);
      }
    };
    walk(root);
    return res;
  }
}

function readText(root, path) {
  if (BINARY_EXT.test(path)) return null;
  const full = join(root, path);
  if (!existsSync(full) || !statSync(full).isFile()) return null;
  const buf = readFileSync(full);
  if (buf.includes(0)) return null;
  return buf.toString('latin1'); // byte-preserving round trip
}

export function check(root) {
  const left = [];
  for (const p of listFiles(root)) {
    const t = readText(root, p);
    if (t !== null && t.includes(FROM)) left.push(...leftovers(p, t));
  }
  if (existsSync(join(root, MAP_FROM))) left.push(`${MAP_FROM}: still named after ${FROM}`);
  return left;
}

export function run(root, { dry = false, gen = true, verbose = false, log = console.log } = {}) {
  const changed = [];
  const keptAll = [];
  let pomChanged = false;
  const moveMap = existsSync(join(root, MAP_FROM));
  if (moveMap && existsSync(join(root, MAP_TO))) throw new Error(`both ${MAP_FROM} and ${MAP_TO} exist: merge them by hand`);
  for (const p of listFiles(root)) {
    const t = readText(root, p);
    if (t === null || !t.includes(FROM)) continue;
    const [after, n, lines, kept] = renameText(p, t);
    keptAll.push(...kept);
    if (!n) continue;
    changed.push(p);
    if (/(^|\/)pom\.xml$/.test(p)) pomChanged = true;
    log(`${dry ? 'would rename' : 'renamed'}  ${p}  (${n})`);
    if (verbose) {
      const a = after.split('\n');
      for (const l of lines) log(`    ${l}: ${Buffer.from(a[l - 1], 'latin1').toString('utf8').trim().slice(0, 150)}`);
    }
    if (!dry) writeFileSync(join(root, p), after, 'latin1');
  }
  if (moveMap) {
    log(`${dry ? 'would move' : 'moved'}  ${MAP_FROM} -> ${MAP_TO}`);
    if (!dry) renameSync(join(root, MAP_FROM), join(root, MAP_TO));
    changed.push(MAP_TO);
  }
  if (keptAll.length) {
    log(`kept as someone else's version (review these; a GATF one here is a bug in this script):`);
    for (const k of keptAll) log('    ' + k);
  }
  const genDocs = join(root, 'tools', 'gen-docs', 'GenDocs.java');
  if (!dry && gen && pomChanged && existsSync(genDocs)) {
    execFileSync('java', [genDocs, 'generate'], { cwd: root, stdio: ['ignore', 'inherit', 'inherit'] });
    log('regenerated  docs/reference (java tools/gen-docs/GenDocs.java generate)');
  }
  return changed;
}

function main(argv) {
  const dry = argv.includes('--dry-run');
  const onlyCheck = argv.includes('--check');
  const verbose = argv.includes('-v') || argv.includes('--verbose');
  const gen = !argv.includes('--no-gen');
  const ri = argv.indexOf('--root');
  const root = ri >= 0 ? argv[ri + 1] : join(dirname(fileURLToPath(import.meta.url)), '..', '..');
  if (!root || !existsSync(root)) {
    console.error('usage: node tools/release/x0-rename.mjs [--dry-run [-v] | --check] [--root <dir>] [--no-gen]');
    process.exit(2);
  }
  if (!onlyCheck) {
    const changed = run(root, { dry, gen, verbose });
    console.log(`${FROM} -> ${TO}: ${changed.length} file(s)${dry ? ' (dry run: nothing written)' : ''}`);
    if (dry) return;
  }
  const left = check(root);
  if (left.length) {
    console.log(`\nstill says ${FROM} outside history${gen ? '' : ' (--no-gen: docs/reference not regenerated)'}:`);
    for (const l of left) console.log('  ' + l);
    process.exit(1);
  }
  console.log(`check: no ${FROM} outside history`);
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) main(process.argv.slice(2));
