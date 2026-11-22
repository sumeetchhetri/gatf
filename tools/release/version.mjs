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
// Δ229 (D-15): GATF release versions are X.Y (6.0, 7.0); a patch release, if ever needed, is X.Y.Z (6.0.1). Older
// releases are X.Y.Z (5.0.0, 5.0.1). Pure and dependency-free: the one comparator for release tags, used by
// bump-version.mjs and website/scripts/prepare.mjs, and by release-tag.sh's semver rule (the same padding).
//
//   node tools/release/version.mjs compare 6.0 6.0.1   prints -1, 0 or 1
//   node tools/release/version.mjs semver 7.0          prints 7.0.0 (the VS Code extension needs three parts)
//   node tools/release/version.mjs newest 5.0.1 6.0 …   prints the highest release among the arguments
import { fileURLToPath } from 'node:url';

/** A release version: X.Y or X.Y.Z, plain digits (no "v", no pre-release suffix, no leading zeros but "0"). */
export const RELEASE = /^(0|[1-9]\d*)\.(0|[1-9]\d*)(?:\.(0|[1-9]\d*))?$/;

/** Pure: [major, minor, patch] (a missing patch is 0), or null when {@code v} is not a release version. */
export function parse(v) {
  const m = RELEASE.exec(String(v ?? '').trim());
  return m ? [Number(m[1]), Number(m[2]), m[3] === undefined ? 0 : Number(m[3])] : null;
}

export function isRelease(v) {
  return parse(v) !== null;
}

/** Pure: -1, 0 or 1. 6.0 < 6.0.1 < 6.1 < 7.0, numerically (6.0.10 > 6.0.9); X.Y and X.Y.0 are equal. Throws on a
 *  non-release version, so a typo never sorts silently. */
export function compare(a, b) {
  const x = parse(a);
  const y = parse(b);
  if (!x) throw new Error(`not a release version: '${a}' (expected X.Y or X.Y.Z)`);
  if (!y) throw new Error(`not a release version: '${b}' (expected X.Y or X.Y.Z)`);
  for (let i = 0; i < 3; i++) if (x[i] !== y[i]) return x[i] < y[i] ? -1 : 1;
  return 0;
}

/** Pure: the three-part form ("7.0" -> "7.0.0"; "6.0.1" stays), for tools that need semver (npm, VS Code). */
export function semver(v) {
  const p = parse(v);
  if (!p) throw new Error(`not a release version: '${v}' (expected X.Y or X.Y.Z)`);
  return p.join('.');
}

/** Pure: the highest release version in {@code tags} (anything else is ignored), or null. When two spell the same
 *  version (7.0 and 7.0.0) the first one wins. */
export function newest(tags) {
  let best = null;
  for (const raw of tags) {
    const t = String(raw).trim();
    if (isRelease(t) && (best === null || compare(t, best) > 0)) best = t;
  }
  return best;
}

/** Pure: the highest release of the line {@code line} ("6.0" -> 6.0, 6.0.1, … but never 6.1), or null. */
export function newestOfLine(line, tags) {
  const m = RELEASE.exec(String(line ?? '').trim());
  const l = m && m[3] === undefined ? parse(line) : null; // a line is X.Y
  if (!l) throw new Error(`not a release line: '${line}' (expected X.Y)`);
  return newest([...tags].filter((t) => {
    const p = parse(String(t).trim());
    return p && p[0] === l[0] && p[1] === l[1];
  }));
}

function cli(argv) {
  const [cmd, ...args] = argv;
  if (cmd === 'compare' && args.length === 2) return String(compare(args[0], args[1]));
  if (cmd === 'semver' && args.length === 1) return semver(args[0]);
  if (cmd === 'newest') return newest(args) ?? '';
  throw new Error('usage: node tools/release/version.mjs compare <a> <b> | semver <v> | newest <v>...');
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  try {
    console.log(cli(process.argv.slice(2)));
  } catch (e) {
    console.error(e.message);
    process.exit(2);
  }
}
