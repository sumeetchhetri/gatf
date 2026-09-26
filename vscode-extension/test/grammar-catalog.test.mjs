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
// Δ202: the generated TextMate grammar and the bundled command catalog stay in step: every catalog keyword is
// highlighted when it starts a statement (brackets and the code-block closer are punctuation, not keywords), and the
// bundled catalog is the docs/seleasy/commands.json it was copied from. Run: npm run test:grammar-catalog
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { createRequire } from 'node:module';

const here = dirname(fileURLToPath(import.meta.url));
const ext = join(here, '..');
const require = createRequire(import.meta.url);
const vsctm = require('vscode-textmate');
const oniguruma = require('vscode-oniguruma');
const wasm = readFileSync(join(dirname(require.resolve('vscode-oniguruma/package.json')), 'release/onig.wasm'));
const onigLib = oniguruma.loadWASM(wasm.buffer).then(() => ({
  createOnigScanner: (p) => new oniguruma.OnigScanner(p),
  createOnigString: (s) => new oniguruma.OnigString(s),
}));
const grammarPath = join(ext, 'syntaxes/seleasy.tmLanguage.json');
const registry = new vsctm.Registry({ onigLib, loadGrammar: async () => vsctm.parseRawGrammar(readFileSync(grammarPath, 'utf8'), grammarPath) });
const grammar = await registry.loadGrammar('source.seleasy');

let pass = 0, fail = 0;
const ok = (name, cond, extra = '') => { if (cond) { pass++; console.log('  ok   ' + name); } else { fail++; console.log('  FAIL ' + name + (extra ? '\n       ' + extra : '')); } };

const bundled = JSON.parse(readFileSync(join(ext, 'src/commands.json'), 'utf8'));
let docs = null;
try {
  docs = JSON.parse(readFileSync(join(ext, '../docs/seleasy/commands.json'), 'utf8'));
} catch {
  /* packaged extension without the repo around it */
}
if (docs) ok('the bundled catalog equals docs/seleasy/commands.json', JSON.stringify(bundled.commands) === JSON.stringify(docs.commands));

// punctuation and the code-block closer: structural, scoped by their own rules (or none) on purpose
const NOT_KEYWORDS = new Set(['{', '}', '[', ']', 'end code']);
const SCOPED = /keyword|comment|support\.function|meta\.embedded/;
const unscoped = [];
for (const c of bundled.commands) {
  if (NOT_KEYWORDS.has(c.keyword)) continue;
  const line = c.keyword + (c.requiresArg ? ' x' : '');
  const first = grammar.tokenizeLine(line, vsctm.INITIAL).tokens[0];
  const scopes = first.scopes.slice(1).join(' ');
  if (first.startIndex !== 0 || !SCOPED.test(scopes)) unscoped.push(c.keyword + ' -> ' + (scopes || '(none)'));
}
ok('every catalog keyword is highlighted at the start of a statement (' + bundled.commands.length + ' keywords)', unscoped.length === 0, unscoped.join('\n       '));

// hyphenated keywords stay whole: the guard must not split them at the '-'
const tok = (line) => grammar.tokenizeLine(line, vsctm.INITIAL).tokens.map((t) => line.slice(t.startIndex, t.endIndex) + '=' + t.scopes.slice(1).join(' '));
ok('ele-screenshot is one keyword token', tok('ele-screenshot id@x shot.png')[0] === 'ele-screenshot=keyword.control.seleasy');
ok('#tv / #transient-variable are provider keywords', tok('#tv v 1')[0].endsWith('keyword.control.provider.seleasy') && tok('#transient-variable v 1')[0] === '#transient-variable=keyword.control.provider.seleasy');
ok('a keyword inside a longer hyphenated word is not highlighted', !tok('my-click-thing')[0].includes('keyword'));
ok('a keyword in a quoted string is a string', tok('type "click here" id@x').some((t) => t.startsWith('"click here"') || (t.startsWith('click') && t.includes('string'))));

console.log(`grammar-catalog: ${pass} passed, ${fail} failed`);
process.exit(fail ? 1 : 0);
