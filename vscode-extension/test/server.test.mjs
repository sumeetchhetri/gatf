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
// Δ202: the seleasy language server (src/server.ts) end to end over LSP stdio: initialize, configuration pull,
// diagnostics (structural + strict keyword), completion (catalog + plugins from a fake GATF /api/plugins + snippets),
// hover, and close. Run: npm run test:server
import { build } from 'esbuild';
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const out = mkdtempSync(join(tmpdir(), 'seleasy-lsp-'));
await build({ entryPoints: [join(here, '../src/server.ts')], outfile: join(out, 'server.cjs'), bundle: true, platform: 'node', format: 'cjs', logLevel: 'silent' });

let pass = 0, fail = 0;
const ok = (name, cond) => { if (cond) { pass++; console.log('  ok   ' + name); } else { fail++; console.log('  FAIL ' + name); } };

// fake GATF server: /api/plugins (one plugin + a builtin that shadows nothing new); records the token it saw
let pluginHits = [];
const gatf = createServer((req, res) => {
  pluginHits.push(req.url);
  if (req.url.startsWith('/api/plugins')) {
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify([{ name: 'greet', kind: 'sdk', summary: 'Says hello', args: [{ name: 'who', required: true }] }, { name: 'click', kind: 'builtin' }]));
  } else {
    res.statusCode = 404;
    res.end();
  }
});
await new Promise((r) => gatf.listen(0, '127.0.0.1', r));
const gatfUrl = 'http://127.0.0.1:' + gatf.address().port;

// ---- a minimal LSP client over stdio ----
const proc = spawn(process.execPath, [join(out, 'server.cjs'), '--stdio'], { stdio: ['pipe', 'pipe', 'inherit'] });
let buf = Buffer.alloc(0);
let id = 0;
const pending = new Map();
const notes = [];
const waiters = [];
let config = { strictDiagnostics: false, gatfUrl, gatfToken: 'tk n' };
const send = (msg) => {
  const body = Buffer.from(JSON.stringify({ jsonrpc: '2.0', ...msg }), 'utf8');
  proc.stdin.write('Content-Length: ' + body.length + '\r\n\r\n');
  proc.stdin.write(body);
};
const request = (method, params) => new Promise((resolve) => { const i = ++id; pending.set(i, resolve); send({ id: i, method, params }); });
const notify = (method, params) => send({ method, params });
proc.stdout.on('data', (d) => {
  buf = Buffer.concat([buf, d]);
  for (;;) {
    const h = buf.indexOf('\r\n\r\n');
    if (h < 0) return;
    const len = Number(/Content-Length: (\d+)/i.exec(buf.slice(0, h).toString())[1]);
    if (buf.length < h + 4 + len) return;
    const msg = JSON.parse(buf.slice(h + 4, h + 4 + len).toString('utf8'));
    buf = buf.slice(h + 4 + len);
    if (msg.id != null && msg.method) {
      // server → client request (workspace/configuration, client/registerCapability…)
      const result = msg.method === 'workspace/configuration' ? msg.params.items.map(() => config) : null;
      send({ id: msg.id, result });
    } else if (msg.id != null) {
      pending.get(msg.id)?.(msg.result);
      pending.delete(msg.id);
    } else {
      notes.push(msg);
      for (const w of [...waiters]) if (w.test(msg)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(msg); }
    }
  }
});
const nextDiag = (uri) => new Promise((resolve, reject) => {
  const t = setTimeout(() => reject(new Error('no diagnostics for ' + uri)), 5000);
  waiters.push({ test: (m) => m.method === 'textDocument/publishDiagnostics' && m.params.uri === uri, resolve: (m) => { clearTimeout(t); resolve(m.params.diagnostics); } });
});
let ver = 1;
const open = async (uri, text) => {
  const p = nextDiag(uri);
  notify('textDocument/didOpen', { textDocument: { uri, languageId: 'seleasy', version: ver++, text } });
  return p;
};
const change = async (uri, text) => {
  const p = nextDiag(uri);
  notify('textDocument/didChange', { textDocument: { uri, version: ver++ }, contentChanges: [{ text }] });
  return p;
};

try {
  const init = await request('initialize', { processId: process.pid, rootUri: null, capabilities: { workspace: { configuration: true } } });
  ok('initialize advertises incremental sync, completion triggers and hover',
    init.capabilities.textDocumentSync === 2 && init.capabilities.hoverProvider === true
    && JSON.stringify(init.capabilities.completionProvider.triggerCharacters) === JSON.stringify(['@', '#', ' ']));
  notify('initialized', {});
  // the server pulls config, then fetches plugins with the token
  for (let i = 0; i < 50 && pluginHits.length === 0; i++) await new Promise((r) => setTimeout(r, 50));
  ok('on start it pulls the seleasy settings and fetches /api/plugins with the token', pluginHits[0] === '/api/plugins?token=tk%20n');

  const A = 'file:///ws/a.sel';
  let d = await open(A, 'open chrome\ngoto http://x // note\nclick id@go\n');
  ok('a clean script has no diagnostics', d.length === 0);

  // only a line that is exactly `{` / `}` opens or closes a block (as sel-lint.py); the error sits on the last opener
  d = await change(A, '{\nclick id@x\n{\nsubtest "s" {\n');
  ok('unclosed blocks are reported', d.length === 1 && d[0].severity === 1 && /2 block\(s\) not closed/.test(d[0].message) && d[0].range.start.line === 2);

  d = await change(A, '}\n]\n');
  ok('a stray } and a stray ] are each an error on their line',
    d.length === 2 && d[0].message.includes('`}` without') && d[0].range.start.line === 0 && d[1].message.includes('`]` without') && d[1].range.start.line === 1);

  d = await change(A, 'open chrome\n/* comment\nstill "*/" comment\n');
  ok('a quoted */ does not close a block comment (unterminated reported at its start)', d.length === 1 && d[0].message.includes('unterminated block comment') && d[0].range.start.line === 1);

  d = await change(A, '/* one */\n<<<\nanything goes {\n');
  ok('an unterminated code block is reported; its body is not linted', d.length === 1 && d[0].message.includes('unterminated code block'));

  d = await change(A, '<<<\n{\n>>>\nbegin code in java\n}\nend code\n[\n  [\n  ]\n]\n');
  ok('closed code blocks and nested value lists are clean', d.length === 0);

  d = await change(A, '[\n[\n');
  ok('unclosed value lists are counted', d.length === 1 && d[0].message.includes('2 value-list(s) not closed'));

  d = await change(A, 'frobnicate x\ngreet World\n');
  ok('unknown leading keywords are silent unless strictDiagnostics is on', d.length === 0);

  config = { ...config, strictDiagnostics: true };
  const p = nextDiag(A);
  notify('workspace/didChangeConfiguration', { settings: { seleasy: config } });
  d = await p;
  ok('strict mode warns on an unknown keyword (and not on a plugin name from the server)',
    d.length === 1 && d[0].severity === 2 && d[0].message.includes('`frobnicate`') && d[0].range.start.character === 0 && d[0].range.end.character === 10);

  d = await change(A, '  wait till visible id@x\n?? id@el\n@call "x"\n#provider p\nclickabc\n// frob\nfrob // x\n');
  ok('multi-word, symbolic and regex-prefixed keywords are known; comments are skipped',
    d.length === 1 && d[0].message.includes('`frob`') && d[0].range.start.line === 6);

  d = await change(A, '^mobileOnly click id@burger\n^flag\n^flag frob id@x\n');
  ok('Δ221: a `^key` modifier is skipped and the statement after it is checked', d.length === 1 && d[0].range.start.line === 2);

  const items = await request('textDocument/completion', { textDocument: { uri: A }, position: { line: 0, character: 0 } });
  const byLabel = new Map(items.map((i) => [i.label, i]));
  ok('completion lists the catalog keywords with their class', byLabel.get('goto')?.detail === 'GotoCommand' && byLabel.get('goto').insertText === 'goto ');
  ok('a bare keyword inserts without a trailing space', byLabel.get('?')?.insertText === '?');
  ok('a plugin from the server is offered with docs; a builtin already in the catalog is not duplicated',
    byLabel.get('greet')?.detail === 'plugin (sdk)' && byLabel.get('greet').documentation.value.includes('args: who')
    && items.filter((i) => i.label === 'click').length === 1);
  ok('block snippets are offered', byLabel.get('if-block')?.insertTextFormat === 2 && byLabel.get('subtest')?.insertText.startsWith('subtest "'));

  await change(A, 'goto http://x\n  click id@a\nnothing here\n');
  let h = await request('textDocument/hover', { textDocument: { uri: A }, position: { line: 0, character: 2 } });
  ok('hover on a keyword shows its command class and match kind', h.contents.value.includes('**goto**') && h.contents.value.includes('GotoCommand') && h.contents.value.includes('requires an argument'));
  h = await request('textDocument/hover', { textDocument: { uri: A }, position: { line: 1, character: 4 } });
  ok('hover lists the qualifiers', h.contents.value.includes('qualifiers: fo, nf'));
  h = await request('textDocument/hover', { textDocument: { uri: A }, position: { line: 2, character: 1 } });
  ok('hover on an unknown word is empty', h === null);
  h = await request('textDocument/hover', { textDocument: { uri: 'file:///nope.sel' }, position: { line: 0, character: 0 } });
  ok('hover on an unknown document is empty', h === null);

  const closed = nextDiag(A);
  notify('textDocument/didClose', { textDocument: { uri: A } });
  ok('closing a document clears its diagnostics', (await closed).length === 0);

  // the server tolerates a GATF server that is down
  gatf.close();
  config = { ...config, gatfUrl: 'http://127.0.0.1:1' };
  const B = 'file:///ws/b.sel';
  await open(B, 'x\n');
  const p2 = nextDiag(B);
  notify('workspace/didChangeConfiguration', { settings: { seleasy: config } });
  d = await p2;
  ok('with the GATF server down plugin names are gone and diagnostics still run', d.length === 1 && d[0].message.includes('`x`'));

  await request('shutdown', null);
  notify('exit', null);
} catch (e) {
  fail++;
  console.log('  FAIL ' + e.message);
} finally {
  proc.kill();
  gatf.close();
  rmSync(out, { recursive: true, force: true });
}
console.log(pass + ' passed, ' + fail + ' failed');
process.exit(fail ? 1 : 0);
