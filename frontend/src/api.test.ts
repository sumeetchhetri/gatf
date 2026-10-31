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
// Δ202: the api.ts client against a mocked fetch: URLs (token, config, path encoding), methods, bodies, and how each
// helper maps a non-2xx reply (throw vs. result object).
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { api, DBG, debugLinesFor, flowLoadFileName, setActiveConfig, getActiveConfig, ISSUE_TRACKER_FILE } from './api';
import type { TestCaseReport } from './api';

type Call = { url: string; init: RequestInit };
let calls: Call[];
let replies: Response[];

const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } });
const text = (body: string, status = 200, headers: Record<string, string> = {}) => new Response(body, { status, headers });
const queue = (...r: Response[]) => replies.push(...r);
const last = () => calls[calls.length - 1];
const hdr = (c: Call, k: string) => (c.init.headers as Record<string, string> | undefined)?.[k];

beforeEach(() => {
  calls = [];
  replies = [];
  sessionStorage.clear();
  setActiveConfig(null);
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init: RequestInit = {}) => {
      calls.push({ url, init });
      const r = replies.shift();
      if (!r) throw new Error('no reply queued for ' + url);
      return r;
    }),
  );
});
afterEach(() => {
  vi.unstubAllGlobals();
  setActiveConfig(null);
  sessionStorage.clear();
});

describe('api.ts: token + active config on every URL', () => {
  it('adds no query when there is no token and no config', async () => {
    queue(json({ dir: 'out', reports: [] }));
    expect(await api.reports()).toEqual({ dir: 'out', reports: [] });
    expect(last().url).toBe('/api/reports');
    expect(hdr(last(), 'Accept')).toBe('application/json');
  });

  it('appends ?token= then &config=, URL-encoded, and & when the URL already has a query', async () => {
    sessionStorage.setItem('token', 'a b&c');
    setActiveConfig('configs/qa env.xml');
    queue(json({}), json([]));
    await api.config();
    expect(last().url).toBe('/api/config?token=a%20b%26c&config=configs%2Fqa%20env.xml');
    await api.history(3);
    expect(last().url).toBe('/api/history?limit=3&token=a%20b%26c&config=configs%2Fqa%20env.xml');
  });

  it('setActiveConfig persists, trims blanks to null, and clears storage', () => {
    setActiveConfig('x.xml');
    expect(getActiveConfig()).toBe('x.xml');
    expect(localStorage.getItem('gatf.activeConfig')).toBe('x.xml');
    setActiveConfig('   ');
    expect(getActiveConfig()).toBeNull();
    expect(localStorage.getItem('gatf.activeConfig')).toBeNull();
  });

  it('getJson throws with status and path on a non-2xx reply', async () => {
    queue(text('nope', 500));
    await expect(api.configs()).rejects.toThrow('HTTP 500 for /api/configs');
  });

  it('the simple GET endpoints hit the documented paths', async () => {
    const cases: [() => Promise<unknown>, string][] = [
      [() => api.testfiles(), '/api/testfiles'],
      [() => api.testfile('a b/c.sel'), '/api/testfile?path=a%20b%2Fc.sel'],
      [() => api.reportData('/reports/x.data.json'), '/reports/x.data.json'],
      [() => api.runResults('/out/gatf-results.json'), '/out/gatf-results.json'],
      [() => api.plugins(), '/api/plugins'],
      [() => api.a11yResult('/r/a.json'), '/r/a.json'],
      [() => api.history(), '/api/history?limit=10'],
      [() => api.misc(), '/misc'],
      [() => api.dsStats(), '/profile?dsnames=all'],
      [() => api.configExecutor(), '/configure?configType=executor'],
      [() => api.configByType('gen erator'), '/configure?configType=gen%20erator'],
      [() => api.recordTestId(), '/record?action=tid'],
      [() => api.recordList(), '/record?action=list'],
      [() => api.recordSteps('s 1'), '/record?action=steps&sessionId=s%201'],
      [() => api.recordPicked('s1'), '/record?action=picked&sessionId=s1'],
      [() => api.coverageIndex('r.html'), '/api/coverage?report=r.html'],
      [() => api.coverageIndex('r.html', 'c 1.json'), '/api/coverage?report=r.html&crawl=c%201.json'],
    ];
    for (const [call, url] of cases) {
      queue(json({}));
      await call();
      expect(last().url).toBe(url);
    }
  });
});

describe('api.ts: test files (Slice C)', () => {
  it('testcaseFiles maps [path, attr|null] pairs', async () => {
    queue(json([['a.sel', 'QQ=='], ['b.xml', null]]));
    expect(await api.testcaseFiles()).toEqual([
      { path: 'a.sel', attr: 'QQ==' },
      { path: 'b.xml', attr: '' },
    ]);
  });

  it('keeps a real "/" in path-valued query params (the console server refuses %2F) and encodes the rest', async () => {
    queue(text('code'));
    expect(await api.readSel('tests/ui/a b.sel')).toBe('code');
    expect(last().url).toBe('/testcases?testcaseFileName=tests/ui/a%20b.sel');
    queue(json(['x']));
    await api.subtests('d/e.sel');
    expect(last().url).toBe('/testcasefiles?testcaseFileName=d/e.sel&allsubtests=true');
    queue(json(['t.sel']));
    await api.resolveRef('d/e.sel', 'inc/x.sel');
    expect(last().url).toBe('/testcasefiles?testcaseFileName=d/e.sel&referencedFile=inc/x.sel');
    queue(json(['t.sel', 4]));
    expect(await api.resolveSubtest('d/e.sel', '@call a/b')).toEqual(['t.sel', 4]);
    expect(last().url).toBe('/testcasefiles?testcaseFileName=d/e.sel&possibleSubtestFuncCall=%40call%20a%2Fb');
    queue(json([]));
    await api.readXmlCases('api/x.xml', 'issuetrackerapi');
    expect(last().url).toBe('/testcases?testcaseFileName=api/x.xml&configType=issuetrackerapi');
  });

  it('getText throws on a non-2xx reply', async () => {
    queue(text('', 404));
    await expect(api.readSel('x.sel')).rejects.toThrow('HTTP 404');
  });

  it('saveSel: ok, structured parse errors, plain-text error, empty error body', async () => {
    queue(text('', 200));
    expect(await api.saveSel('a.sel', 'open chrome')).toEqual({ ok: true });
    expect(last().init.method).toBe('POST');
    expect(last().init.body).toBe('open chrome');
    expect(hdr(last(), 'Content-Type')).toBe('text/plain; charset=utf-8');

    queue(json({ error: ['', 3, 'bad', 'msg'], others: [['', 5, 'b2', 'm2']] }, 400));
    expect(await api.saveSel('a.sel', 'x')).toEqual({
      ok: false,
      errors: [
        ['', 3, 'bad', 'msg'],
        ['', 5, 'b2', 'm2'],
      ],
    });

    queue(json({ unrelated: 1 }, 400));
    expect(await api.saveSel('a.sel', 'x')).toEqual({ ok: false, errors: [], message: '{"unrelated":1}' });

    queue(text('disk full', 500));
    expect(await api.saveSel('a.sel', 'x')).toEqual({ ok: false, errors: [], message: 'disk full' });

    queue(text('', 503));
    expect(await api.saveSel('a.sel', 'x')).toEqual({ ok: false, errors: [], message: 'HTTP 503' });
  });

  it('create / rename / delete send the right method and URL; errors surface the server message', async () => {
    queue(text('ok'), text('ok'), text('ok'));
    await api.createTestcaseFile('a/b.sel');
    expect([last().init.method, last().url]).toEqual(['POST', '/testcasefiles?testcaseFileName=a/b.sel']);
    await api.renameTestcaseFile('a/b.sel', 'a/c d.sel');
    expect([last().init.method, last().url]).toEqual([
      'PUT',
      '/testcasefiles?testcaseFileName=a/b.sel&testcaseFileNameTo=a/c%20d.sel',
    ]);
    await api.deleteTestcaseFile('a/c.sel');
    expect(last().init.method).toBe('DELETE');

    queue(json({ message: 'File exists' }, 400));
    await expect(api.createTestcaseFile('x.sel')).rejects.toThrow('File exists');
    queue(json({ error: 'Bad name' }, 400));
    await expect(api.createTestcaseFile('x.sel')).rejects.toThrow('Bad name');
    queue(text('plain failure', 500));
    await expect(api.createTestcaseFile('x.sel')).rejects.toThrow('plain failure');
    queue(text('', 502));
    await expect(api.createTestcaseFile('x.sel')).rejects.toThrow('HTTP 502');
  });

  it('uploadTestFile posts raw bytes, honours overwrite, and defaults missing lists', async () => {
    queue(json({ written: ['a.sel'], skipped: ['b.sel'] }));
    const blob = new Blob(['zip']);
    expect(await api.uploadTestFile('dir/x.zip', blob, true)).toEqual({ written: ['a.sel'], skipped: ['b.sel'] });
    expect(last().url).toBe('/testcasefiles?testcaseFileName=dir/x.zip&upload=true&overwrite=true');
    expect(hdr(last(), 'Content-Type')).toBe('application/octet-stream');
    expect(last().init.body).toBe(blob);
    queue(json({}));
    expect(await api.uploadTestFile('x.sel', blob)).toEqual({ written: [], skipped: [] });
    expect(last().url).toBe('/testcasefiles?testcaseFileName=x.sel&upload=true');
  });

  it('add / update / delete case: JSON bodies, tcName and the testcasename header', async () => {
    queue(text('{}'), text('{}'), text('{}'));
    await api.addCase('api/a.xml', { name: 'T1', url: '/x' }, 'executor');
    expect(last().url).toBe('/testcases?testcaseFileName=api/a.xml&configType=executor');
    expect(JSON.parse(String(last().init.body))).toEqual({ name: 'T1', url: '/x' });
    await api.updateCase('api/a.xml', 'Old name', { name: 'T2' });
    expect([last().init.method, last().url]).toEqual(['PUT', '/testcases?testcaseFileName=api/a.xml&tcName=Old%20name']);
    await api.deleteCase('api/a.xml', 'T2');
    expect(last().init.method).toBe('DELETE');
    expect(hdr(last(), 'testcasename')).toBe('T2');
  });
});

describe('api.ts: config (Slice B)', () => {
  it('postJson returns parsed JSON, or the text when it is not JSON', async () => {
    queue(json({ saved: true }));
    expect(await api.saveConfigExecutor({ a: 1 })).toEqual({ saved: true });
    expect(last().init.method).toBe('POST');
    expect(JSON.parse(String(last().init.body))).toEqual({ a: 1 });
    queue(text('OK'));
    expect(await api.saveConfig('generator', {})).toBe('OK');
    expect(last().url).toBe('/configure?configType=generator');
  });

  it('postJson throws the server message (JSON message/error, else text, else status)', async () => {
    queue(json({ message: 'bad port' }, 400));
    await expect(api.saveConfigExecutor({})).rejects.toThrow('bad port');
    queue(text('raw', 400));
    await expect(api.saveConfigExecutor({})).rejects.toThrow('raw');
    queue(text('', 500));
    await expect(api.saveConfigExecutor({})).rejects.toThrow('HTTP 500');
  });
});

describe('api.ts: auth (Slice E)', () => {
  it('probeAuth: 401 → auth, 2xx → ok, other → error, network failure → error', async () => {
    queue(text('', 401));
    expect(await api.probeAuth()).toBe('auth');
    queue(json({}));
    expect(await api.probeAuth()).toBe('ok');
    queue(text('', 500));
    expect(await api.probeAuth()).toBe('error');
    (fetch as unknown as ReturnType<typeof vi.fn>).mockRejectedValueOnce(new Error('down'));
    expect(await api.probeAuth()).toBe('error');
  });

  it('login stores the token; 401, missing token and network errors are reported; logout clears it', async () => {
    queue(json({ token: 'T1' }));
    expect(await api.login('u s', 'p&w')).toEqual({ ok: true });
    expect(last().init.body).toBe('username=u%20s&password=p%26w');
    expect(last().url).toBe('/login');
    expect(sessionStorage.getItem('token')).toBe('T1');
    api.logout();
    expect(sessionStorage.getItem('token')).toBeNull();

    queue(text('', 401));
    expect(await api.login('u', 'p')).toEqual({ ok: false, error: 'Invalid username or password' });
    queue(text('', 500));
    expect(await api.login('u', 'p')).toEqual({ ok: false, error: 'HTTP 500' });
    queue(json({}));
    expect(await api.login('u', 'p')).toEqual({ ok: false, error: 'No token returned' });
    (fetch as unknown as ReturnType<typeof vi.fn>).mockRejectedValueOnce(new Error('offline'));
    expect(await api.login('u', 'p')).toEqual({ ok: false, error: 'offline' });
  });

  it('never puts the password in the URL', async () => {
    queue(json({ token: 'T' }));
    await api.login('u', 's3cret');
    expect(last().url).not.toContain('s3cret');
  });
});

describe('api.ts: execution (Slice D1)', () => {
  it('execStart PUTs the file list with the filter query; poll GETs; stop DELETEs', async () => {
    queue(json({ error: 'Execution Started' }));
    const r = await api.execStart('api', ['a.xml', 'b.sel'], '&grep=login');
    expect(r).toEqual({ ok: true, data: { error: 'Execution Started' } });
    expect(last().url).toBe('/execute?pluginType=api&grep=login');
    expect(last().init.method).toBe('PUT');
    expect(JSON.parse(String(last().init.body))).toEqual(['a.xml', 'b.sel']);
    queue(json({ error: 'Execution already in progress..' }, 400));
    const p = await api.execPoll('api');
    expect(p.ok).toBe(false);
    expect(last().init.method).toBe('GET');
    expect(last().init.body).toBeUndefined();
    queue(text('', 500));
    expect(await api.execStop('api')).toEqual({ ok: false, data: { error: 'HTTP 500' } });
    queue(text('stopped', 200));
    expect((await api.execStop('api')).data).toEqual({ error: 'stopped' });
  });
});

describe('api.ts: debugger (Slice D2)', () => {
  it('DBG codes and breakpoint helpers send the 0-based index', () => {
    expect(DBG.addBreakpoint(5)).toBe('b4');
    expect(DBG.removeBreakpoint(1)).toBe('r0');
    expect(DBG.STEP_OVER).toBe('-3');
    expect(DBG.RESTART_SUBTEST).toBe('-8');
  });

  it('dbg builds the PUT URL (with optional sline) and parses JSON, plain text and empty bodies', async () => {
    queue(json({ s: true, p: 3 }));
    expect(await api.dbg('-3', 'ui/a.sel', 'main', '42')).toEqual({ s: true, p: 3 });
    expect(last().url).toBe('/reports?action=debug&line=-3&testcaseFileName=ui/a.sel&testCaseName=main&sessionId=42');
    expect(last().init.method).toBe('PUT');
    queue(json({ s: true }));
    await api.dbg('b4', 'a.sel', 't', '1', '7');
    expect(last().url).toMatch(/&sline=7$/);
    queue(text('Fail: no session'));
    expect(await api.dbg('0', 'a.sel', 't', '1')).toEqual({ s: false, m: 'Fail: no session' });
    queue(text('', 500));
    expect(await api.dbg('0', 'a.sel', 't', '1')).toEqual({ s: false, m: 'HTTP 500' });
    queue(text('null'));
    expect(await api.dbg('0', 'a.sel', 't', '1')).toEqual({ s: false, m: 'null' });
  });

  it('debugStreamUrl carries the token; debugWsUrl follows the page protocol', () => {
    sessionStorage.setItem('token', 'tk');
    expect(api.debugStreamUrl('9 9')).toBe('/reports?action=debugStream&sessionId=9%209&token=tk');
    // Δ188: the WebSocket upgrade carries the token too (the upgrade is refused without it when a token is needed)
    expect(api.debugWsUrl()).toBe('ws://' + location.host + '/gatfjdb?token=tk');
  });

  it('debugLinesFor flattens the nested line map for one file', () => {
    const l = { 'a.sel': [[1, [[4]], [7, [9]]], 'x'], 'b.sel': [[2]] };
    expect([...debugLinesFor(l, 'a.sel')].sort((x, y) => x - y)).toEqual([1, 4, 7, 9]);
    expect(debugLinesFor(l, 'missing').size).toBe(0);
    expect(debugLinesFor(null, 'a.sel').size).toBe(0);
    expect(debugLinesFor('str', 'a.sel').size).toBe(0);
  });

  it('runPut helpers: playTest, pausedLine, pauseEl on/off, restartSubtest, stopRun', async () => {
    queue(json({ running: true }), json({ line: 3 }), json({}), json({}), json({}), text('bye'), text('', 500));
    await api.playTest('ui/a.sel', 'my test');
    expect(last().url).toBe('/reports?action=playTest&testcaseFileName=ui/a.sel&testCaseName=my%20test');
    expect(await api.pausedLine()).toEqual({ line: 3 });
    await api.pauseEl(true);
    expect(last().url).toBe('/reports?action=pauseElSearch');
    await api.pauseEl(false);
    expect(last().url).toBe('/reports?action=unPauseElSearch');
    await api.restartSubtest();
    expect(await api.stopRun()).toEqual({ m: 'bye' });
    expect(await api.stopRun()).toEqual({ m: 'HTTP 500' });
  });

  it('liveFrame: 204 → null, 200 → frame with headers, other → throws', async () => {
    queue(new Response(null, { status: 204 }));
    expect(await api.liveFrame('a.sel', 3)).toBeNull();
    expect(last().url).toBe('/api/live?file=a.sel&after=3');
    queue(new Response('img', { status: 200, headers: { 'X-Frame-Seq': '4', 'X-Frame-Ts': '99', 'X-Frame-Ended': 'true' } }));
    const f = await api.liveFrame('a.sel', 3);
    expect(f && { seq: f.seq, ts: f.ts, ended: f.ended, size: f.blob.size }).toEqual({ seq: 4, ts: 99, ended: true, size: 3 });
    queue(new Response('', { status: 200 }));
    const g = await api.liveFrame('a.sel', 0);
    expect(g && [g.seq, g.ts, g.ended]).toEqual([0, 0, false]);
    queue(text('', 500));
    await expect(api.liveFrame('a.sel', 0)).rejects.toThrow('HTTP 500 for /api/live');
  });
});

describe('api.ts: API play / replay / defects', () => {
  const rep = { name: 'T', status: 'Failed' } as unknown as TestCaseReport;
  it('playApiTest and replayApiTest PUT and parse the fresh report', async () => {
    queue(text(JSON.stringify({ status: 'Success' })), text(JSON.stringify({ status: 'Failed' })));
    expect(await api.playApiTest('api/a.xml', 'Get one')).toEqual({ status: 'Success' });
    expect(last().url).toBe('/reports?action=playTest&testcaseFileName=api/a.xml&testCaseName=Get%20one');
    expect(await api.replayApiTest('api/a.xml', 'Get one', rep)).toEqual({ status: 'Failed' });
    expect(last().url).toContain('action=replayTest');
    expect(JSON.parse(String(last().init.body))).toEqual({ name: 'T', status: 'Failed' });
  });

  it('issueApis lists the tracker cases except authapi and blanks', async () => {
    queue(json([{ name: 'authapi' }, { name: 'jira' }, {}, { name: 'github' }]));
    expect(await api.issueApis()).toEqual(['jira', 'github']);
    expect(last().url).toBe('/testcases?testcaseFileName=' + ISSUE_TRACKER_FILE + '&configType=issuetrackerapi');
  });

  it('raiseDefect: getContent with a status returns at once; otherwise createIssue is sent', async () => {
    queue(text(JSON.stringify({ status: 'Success', url: 'u' })));
    expect(await api.raiseDefect('jira', rep)).toEqual({ status: 'Success', url: 'u' });
    expect(calls).toHaveLength(1);
    expect(last().url).toContain('action=getContent&isExternalLogsApi=true');

    queue(text(JSON.stringify({ url: '/issue', requestContent: '{"t":1}' })), text(JSON.stringify({ status: 'Success' })));
    expect(await api.raiseDefect('jira', rep)).toEqual({ status: 'Success' });
    expect(last().url).toContain('action=createIssue');
    expect(JSON.parse(String(last().init.body))).toEqual({ url: '/issue', requestContent: '{"t":1}' });
  });

  it('downloadTestDocs names the file from Content-Disposition (or the default) and throws the body on error', async () => {
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    const orig = { createObjectURL: URL.createObjectURL, revokeObjectURL: URL.revokeObjectURL };
    Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:x'), revokeObjectURL: vi.fn() });
    try {
    queue(new Response(new Blob(['x']), { headers: { 'Content-Disposition': 'attachment; filename="docs.xlsx"' } }));
    expect(await api.downloadTestDocs()).toBe('docs.xlsx');
    expect(last().url).toBe('/misc?action=testdocs&format=xlsx');
    queue(new Response(new Blob(['x'])));
    expect(await api.downloadTestDocs('csv')).toBe('gatf-testdocs-csv.zip');
    queue(new Response(new Blob(['x'])));
    expect(await api.downloadTestDocs('xlsx')).toBe('gatf-testcases.xlsx');
    expect(click).toHaveBeenCalledTimes(3);
    queue(text('no docs', 500));
    await expect(api.downloadTestDocs()).rejects.toThrow('no docs');
    queue(text('', 500));
    await expect(api.downloadTestDocs()).rejects.toThrow('HTTP 500');
    } finally {
      await new Promise((r) => setTimeout(r, 0)); // downloadTestDocs revokes its object URL on a 0 ms timer
      click.mockRestore();
      Object.assign(URL, orig);
    }
  });
});

describe('api.ts: import / flow → load', () => {
  it('importSource: single source as text/plain with every flag in the query', async () => {
    queue(json({ kind: 'xml', content: '<x/>' }));
    await api.importSource('openapi', 'pet store.xml', true, 'openapi: 3', 'GET /pets', true);
    expect(last().url).toBe('/import?type=openapi&fileName=pet%20store.xml&save=true&filter=GET%20%2Fpets&negative=true');
    expect(hdr(last(), 'Content-Type')).toBe('text/plain; charset=utf-8');
    expect(last().init.body).toBe('openapi: 3');
  });

  it('importSource: a bundle with files goes as JSON with &bundle=true; an empty bundle does not', async () => {
    queue(json({}), json({}));
    await api.importSource('openapi', '', false, 'main', undefined, false, { mainName: 'm.yaml', files: { 'a.yaml': 'A' } });
    expect(last().url).toBe('/import?type=openapi&bundle=true');
    expect(JSON.parse(String(last().init.body))).toEqual({ main: 'main', mainName: 'm.yaml', files: { 'a.yaml': 'A' } });
    await api.importSource('curl', '', false, 'curl x', undefined, false, { files: {} });
    expect(last().url).toBe('/import?type=curl');
    expect(last().init.body).toBe('curl x');
  });

  it('importSource: a failed reply returns its error (or HTTP status), never throws', async () => {
    queue(json({ error: 'bad yaml' }, 400), text('<html>', 500));
    expect((await api.importSource('openapi', '', false, 'x')).error).toBe('bad yaml');
    expect((await api.importSource('openapi', '', false, 'x')).error).toBe('HTTP 500');
  });

  it('flowToLoad: options go in the query; an error reply throws', async () => {
    queue(json({ kind: 'xml', savedPath: 'a-load.xml' }));
    const d = await api.flowToLoad('{"log":{}}', 'a-load.xml', { users: 5, durationSeconds: 30, rate: 10, engine: 'wperfk' });
    expect(d.savedPath).toBe('a-load.xml');
    expect(last().url).toBe('/import?type=flow&save=true&fileName=a-load.xml&users=5&duration=30&rate=10&engine=wperfk');
    queue(json({}));
    await api.flowToLoad('{}', 'b.xml');
    expect(last().url).toBe('/import?type=flow&save=true&fileName=b.xml');
    queue(json({ error: 'empty har' }));
    await expect(api.flowToLoad('{}', 'b.xml')).rejects.toThrow('empty har');
    queue(text('oops', 500));
    await expect(api.flowToLoad('{}', 'b.xml')).rejects.toThrow('HTTP 500');
  });

  it('flowLoadFileName derives a safe -load.xml name', () => {
    expect(flowLoadFileName('tests/ui/login.sel', 'r1')).toBe('login-load.xml');
    expect(flowLoadFileName('C:\\x\\my flow.sel', 'r1')).toBe('my_flow-load.xml');
    expect(flowLoadFileName(null, 'run-7')).toBe('run-7-load.xml');
    expect(flowLoadFileName('', '')).toBe('flow-load.xml');
    expect(flowLoadFileName('a-load.sel', 'r')).toBe('a-load.xml');
  });
});

describe('api.ts: record / crawl / heal', () => {
  it('record start/stop/save/pick POST and fill error from the status', async () => {
    queue(json({ armed: true, pick: null }));
    expect(await api.recordStart('http://x/?a=1')).toEqual({ armed: true, pick: null });
    expect(last().url).toBe('/record?action=start&url=http%3A%2F%2Fx%2F%3Fa%3D1&browser=chrome');
    expect(last().init.method).toBe('POST');
    queue(text('boom', 500));
    expect(await api.recordStop('s1')).toEqual({ error: 'HTTP 500' });
    queue(json({ error: 'no session' }, 404));
    expect(await api.recordSave('s1', 'a.sel')).toEqual({ error: 'no session' });
    expect(last().url).toBe('/record?action=save&sessionId=s1&fileName=a.sel');
    queue(json({ armed: false }));
    await api.recordPick('s1', false);
    expect(last().url).toBe('/record?action=pick&sessionId=s1&on=false');
  });

  it('rankLocator posts only cand + sel and maps failures', async () => {
    queue(json({ ranked: [] }));
    await api.rankLocator({ cand: [], sel: 'css' } as never);
    expect(JSON.parse(String(last().init.body))).toEqual({ cand: [], sel: 'css' });
    queue(text('x', 500));
    expect((await api.rankLocator({ cand: [], sel: '' } as never)).error).toBe('HTTP 500');
  });

  it('crawl calls use the right methods and bodies', async () => {
    queue(json({ sessionId: 'c1' }), json({ pages: [] }), json({}), json({}), json({ error: 'x' }, 400), text('', 502));
    expect(await api.crawlStart({ seed: 'http://s' } as never)).toEqual({ sessionId: 'c1' });
    expect(last().init.method).toBe('POST');
    expect(hdr(last(), 'Content-Type')).toBe('application/json');
    await api.crawlStatus('c1');
    expect([last().init.method, last().init.body]).toEqual(['GET', undefined]);
    await api.crawlStop('c1');
    await api.crawlResult('c1');
    expect(await api.crawlSave('c1', 'site.sel')).toEqual({ error: 'x' });
    expect(last().url).toBe('/crawl?action=save&sessionId=c1&fileName=site.sel');
    expect(await api.crawlStatus('c1')).toEqual({ error: 'HTTP 502' });
  });

  it('heal / healApply return the HTTP status with the body; 409 with a status is a result, not an error', async () => {
    queue(json({ proposals: [] }), json({ status: 'conflict' }, 409), text('', 500));
    expect(await api.heal({ trace: 't.zip' })).toEqual({ proposals: [], httpStatus: 200 });
    expect(await api.healApply('h1', 0)).toEqual({ status: 'conflict', httpStatus: 409 });
    expect(JSON.parse(String(last().init.body))).toEqual({ healId: 'h1', rank: 0 });
    expect(await api.heal({})).toEqual({ error: 'HTTP 500', httpStatus: 500 });
  });
});
