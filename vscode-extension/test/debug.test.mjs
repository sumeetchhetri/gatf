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
// Δ202: the seleasy Debug Adapter (src/seleasyDebug.ts) driven through DAP requests (handleMessage /
// onDidSendMessage, as VS Code's inline adapter does) against a fake GATF `PUT /reports?action=debug` server.
// Run: npm run test:debug
import { build } from 'esbuild';
import { createServer } from 'node:http';
import { mkdtempSync, rmSync, writeFileSync, mkdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const here = dirname(fileURLToPath(import.meta.url));
const out = mkdtempSync(join(tmpdir(), 'seleasy-dap-'));
await build({ entryPoints: [join(here, '../src/seleasyDebug.ts')], outfile: join(out, 'dbg.cjs'), bundle: true, platform: 'node', format: 'cjs', logLevel: 'silent' });
const { SeleasyDebugSession } = createRequire(import.meta.url)(join(out, 'dbg.cjs'));

let pass = 0, fail = 0;
const ok = (name, cond) => { if (cond) { pass++; console.log('  ok   ' + name); } else { fail++; console.log('  FAIL ' + name); } };

// a workspace with the script, so stackTrace can resolve an absolute source path
const ws = join(out, 'ws');
mkdirSync(join(ws, 'ui'), { recursive: true });
writeFileSync(join(ws, 'ui/a.sel'), 'open chrome\ngoto http://x\n@call login\nclick #go\n');
writeFileSync(join(ws, 'login.sel'), 'type #u x\n');

// ---- fake GATF debug endpoint: replies come from a per-line-code script; every hit is recorded ----
let hits = [];
let replies = {};
let raw = null; // when set, the next reply is this raw body/status
const gatf = createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  const q = Object.fromEntries(u.searchParams);
  hits.push({ method: req.method, path: u.pathname, ...q });
  if (raw) {
    const r = raw;
    raw = null;
    res.statusCode = r.status;
    res.end(r.body);
    return;
  }
  const code = q.line.startsWith('b') || q.line.startsWith('r') ? q.line[0] : q.line;
  const rep = replies[code];
  const body = typeof rep === 'function' ? rep(q) : rep ?? { s: true };
  res.setHeader('Content-Type', 'application/json');
  res.end(JSON.stringify(body));
});
await new Promise((r) => gatf.listen(0, '127.0.0.1', r));
const gatfUrl = 'http://127.0.0.1:' + gatf.address().port + '/';

// ---- a tiny DAP client around the inline adapter ----
function client() {
  const s = new SeleasyDebugSession();
  const msgs = [];
  const waiters = [];
  let seq = 1;
  s.onDidSendMessage((m) => {
    msgs.push(m);
    for (const w of [...waiters]) if (w.test(m)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(m); }
  });
  const waitFor = (test, what) => new Promise((resolve, reject) => {
    const hit = msgs.find(test);
    if (hit) { msgs.splice(msgs.indexOf(hit), 1); return resolve(hit); }
    const t = setTimeout(() => reject(new Error('timed out waiting for ' + what)), 5000);
    waiters.push({ test, resolve: (m) => { clearTimeout(t); msgs.splice(msgs.indexOf(m), 1); resolve(m); } });
  });
  const req = (command, args) => {
    const id = seq++;
    // VS Code always sends pathFormat 'path' on initialize; the adapter refuses anything else
    const a = command === 'initialize' ? { adapterID: 'seleasy', pathFormat: 'path', linesStartAt1: true, columnsStartAt1: true, ...args } : args;
    s.handleMessage({ seq: id, type: 'request', command, arguments: a });
    return waitFor((m) => m.type === 'response' && m.request_seq === id, command);
  };
  const event = (name) => waitFor((m) => m.type === 'event' && m.event === name, 'event ' + name);
  return { s, req, event, msgs };
}

try {
  // ---- happy path ----
  replies = {
    '0': { s: true, c: 'open chrome\r\ngoto http://x\r\n@call login\r\nclick #go', l: { 'ui/a.sel': [[1], [2, [3]], [4]] }, i: 2 },
    '-3': { s: true, p: 3 },
    '-1': { s: true, p: 1, t: 'login.sel' },
    '-2': { s: true, p: 4, t: 'ui/a.sel' },
    '-5': { s: true, p: 2 },
    '-4': { s: true, p: 4 },
    '-7': { r: true, p: 4 },
  };
  const c = client();
  const init = await c.req('initialize', { adapterID: 'seleasy', linesStartAt1: true, columnsStartAt1: true });
  ok('initialize: configurationDone + terminate supported, no step back', init.body.supportsConfigurationDoneRequest && init.body.supportsTerminateRequest && init.body.supportsStepBack === false);
  await c.event('initialized');

  const launch = await c.req('launch', { testcaseFile: 'ui/a.sel', gatfUrl, gatfToken: 't k', workspaceRoot: ws, stopOnEntry: true });
  ok('launch succeeds', launch.success === true);
  const first = hits[0];
  ok('launch sends line=0 for the file over PUT /reports?action=debug with the token',
    first.method === 'PUT' && first.path === '/reports' && first.action === 'debug' && first.line === '0' && first.testcaseFileName === 'ui/a.sel' && first.token === 't k' && first.testCaseName === '');
  ok('the session id is generated per launch', /^vsc-[a-z0-9]+-[a-z0-9]+$/.test(first.sessionId));
  let ev = await c.event('stopped');
  ok('stopOnEntry stops with reason entry', ev.body.reason === 'entry' && ev.body.threadId === 1);

  let st = await c.req('stackTrace', { threadId: 1 });
  ok('the frame is at the init line in the resolved workspace file', st.body.stackFrames[0].line === 2 && st.body.stackFrames[0].source.path === join(ws, 'ui/a.sel') && st.body.totalFrames === 1);

  hits = [];
  const bp = await c.req('setBreakpoints', { source: { path: join(ws, 'ui/a.sel') }, breakpoints: [{ line: 3 }, { line: 5 }] });
  ok('new breakpoints go to the server as b<line-1>', hits.map((h) => h.line).join(',') === 'b2,b4');
  ok('breakpoints are verified against the debuggable lines', JSON.stringify(bp.body.breakpoints) === JSON.stringify([{ verified: true, line: 3 }, { verified: false, line: 5 }]));
  hits = [];
  await c.req('setBreakpoints', { source: { path: join(ws, 'ui/a.sel') }, breakpoints: [{ line: 5 }, { line: 1 }] });
  ok('the set is reconciled: only additions and removals are sent', hits.map((h) => h.line).sort().join(',') === 'b0,r2');
  hits = [];
  const other = await c.req('setBreakpoints', { source: { path: '/outside/x.sel' }, breakpoints: [{ line: 7 }] });
  ok('breakpoints in another file are sent and reported verified', hits[0].line === 'b6' && other.body.breakpoints[0].verified === true);

  await c.req('configurationDone', {});

  hits = [];
  await c.req('next', { threadId: 1 });
  ev = await c.event('stopped');
  ok('next sends -3 and stops on the reported line', hits[0].line === '-3' && ev.body.reason === 'step');
  st = await c.req('stackTrace', { threadId: 1 });
  ok('…at line 3', st.body.stackFrames[0].line === 3);

  hits = [];
  await c.req('stepIn', { threadId: 1 });
  await c.event('stopped');
  ok('stepIn sends -1 with the current source line as sline', hits[0].line === '-1' && hits[0].sline === '@call login');
  st = await c.req('stackTrace', { threadId: 1 });
  ok('stepping into another file moves the frame there (resolved by basename)', st.body.stackFrames[0].name === 'login.sel' && st.body.stackFrames[0].source.path === join(ws, 'login.sel') && st.body.stackFrames[0].line === 1);

  hits = [];
  await c.req('stepOut', { threadId: 1 });
  await c.event('stopped');
  ok('stepOut sends -2', hits[0].line === '-2');

  hits = [];
  await c.req('pause', { threadId: 1 });
  ev = await c.event('stopped');
  ok('pause sends -5 and stops with reason pause', hits[0].line === '-5' && ev.body.reason === 'pause');

  hits = [];
  await c.req('continue', { threadId: 1 });
  ev = await c.event('stopped');
  ok('continue sends -4 then a -7 heartbeat, and stops at the breakpoint', hits.map((h) => h.line).join(',') === '-4,-7' && ev.body.reason === 'breakpoint');

  const th = await c.req('threads', {});
  ok('one thread named seleasy', th.body.threads.length === 1 && th.body.threads[0].name === 'seleasy');
  const sc = await c.req('scopes', { frameId: 1 });
  const vars = await c.req('variables', { variablesReference: sc.body.scopes[0].variablesReference });
  const v = Object.fromEntries(vars.body.variables.map((x) => [x.name, x.value]));
  ok('variables expose file, line and session', v.file === 'ui/a.sel' && v.line === '4' && v.session === first.sessionId);

  // the end of the run: a step reply with r=false terminates
  replies['-3'] = { s: true, p: 4, r: false };
  await c.req('next', { threadId: 1 });
  await c.event('terminated');
  ok('a step that reports r=false ends the session', true);

  hits = [];
  await c.req('disconnect', {});
  ok('disconnect sends -6 once', hits.filter((h) => h.line === '-6').length === 1);
  hits = [];
  await c.req('terminate', {});
  ok('a second teardown sends nothing', hits.length === 0);

  // ---- launch without stopOnEntry: continues to the first breakpoint, or to the end ----
  replies = { '0': { s: true, c: 'a', l: {}, i: 0 }, '-4': {}, '-7': { r: false } };
  const c2 = client();
  await c2.req('initialize', {});
  hits = [];
  await c2.req('launch', { testcaseFile: '/abs/missing.sel', gatfUrl, stopOnEntry: false, workspaceRoot: '' });
  await c2.event('terminated');
  ok('stopOnEntry=false continues straight away (-4, -7) and a finished heartbeat terminates', hits.map((h) => h.line).join(',') === '0,-4,-7');
  ok('no token in the URL when none is configured', hits.every((h) => h.token === undefined));
  const st2 = await c2.req('stackTrace', { threadId: 1 });
  ok('a missing absolute file keeps its path; line defaults to 1', st2.body.stackFrames[0].source.path === '/abs/missing.sel' && st2.body.stackFrames[0].line === 1);
  await c2.req('disconnect', {});

  // ---- a step the server rejects outright ends the session ----
  replies = { '0': { s: true, c: 'a', i: 1 }, '-3': { s: false, m: 'no session' } };
  const c3 = client();
  await c3.req('initialize', {});
  await c3.req('launch', { testcaseFile: 'r.sel', gatfUrl, workspaceRoot: '' });
  await c3.event('stopped');
  const st3 = await c3.req('stackTrace', { threadId: 1 });
  ok('an unresolvable relative file gives a path-less source', st3.body.stackFrames[0].source.path === undefined && st3.body.stackFrames[0].source.name === 'r.sel');
  await c3.req('next', { threadId: 1 });
  await c3.event('terminated');
  ok('a rejected step (s=false, no line) terminates', true);
  await c3.req('disconnect', {});

  // ---- a failed start is an error response that names the server ----
  replies = { '0': { s: false, m: 'Already debugging' } };
  const c4 = client();
  await c4.req('initialize', {});
  const bad = await c4.req('launch', { testcaseFile: 'x.sel', gatfUrl });
  ok('a rejected start fails launch with the server message and URL', bad.success === false && bad.body.error.format.includes('Already debugging') && bad.body.error.format.includes(gatfUrl.replace(/\/$/, '')));

  raw = { status: 500, body: '' };
  const c5 = client();
  await c5.req('initialize', {});
  const bad2 = await c5.req('launch', { testcaseFile: 'x.sel', gatfUrl });
  ok('an empty 500 reply becomes HTTP 500', bad2.success === false && bad2.body.error.format.includes('HTTP 500'));

  raw = { status: 200, body: 'Fail: no such file' };
  const c6 = client();
  await c6.req('initialize', {});
  const bad3 = await c6.req('launch', { testcaseFile: 'x.sel', gatfUrl });
  ok('a plain-text reply is surfaced as the message', bad3.body.error.format.includes('Fail: no such file'));

  const c7 = client();
  await c7.req('initialize', {});
  const bad4 = await c7.req('launch', { testcaseFile: 'x.sel', gatfUrl: 'not a url' });
  ok('a malformed gatfUrl fails launch without a request', bad4.success === false && bad4.body.error.format.includes('bad gatfUrl'));

  const c8 = client();
  await c8.req('initialize', {});
  const bad5 = await c8.req('launch', { testcaseFile: 'x.sel', gatfUrl: 'http://127.0.0.1:1' });
  ok('a server that is down fails launch with the connection error', bad5.success === false && /ECONNREFUSED|connect/.test(bad5.body.error.format));

  // ---- the heartbeat notices the run ending ----
  replies = { '0': { s: true, c: 'a', i: 1 }, '-7': { r: true, t: 'other.sel' } };
  const c9 = client();
  await c9.req('initialize', {});
  await c9.req('launch', { testcaseFile: 'a.sel', gatfUrl });
  await c9.event('stopped');
  await new Promise((r) => setTimeout(r, 1700));
  let st9 = await c9.req('stackTrace', { threadId: 1 });
  ok('the 1.5 s heartbeat follows the current file', st9.body.stackFrames[0].name === 'other.sel');
  replies['-7'] = { r: false };
  await c9.event('terminated');
  ok('a heartbeat with r=false terminates the session', true);
  await c9.req('disconnect', {});
} catch (e) {
  fail++;
  console.log('  FAIL ' + e.message);
} finally {
  gatf.close();
  rmSync(out, { recursive: true, force: true });
}
console.log(pass + ' passed, ' + fail + ' failed');
process.exit(fail ? 1 : 0);
