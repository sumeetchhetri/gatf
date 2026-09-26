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
// Δ202: extension activation + the F5 debug-configuration provider (src/extension.ts) against stubbed `vscode` and
// `vscode-languageclient/node` modules, plus the package.json contributions they rely on. Run: npm run test:extension
import { build } from 'esbuild';
import { mkdtempSync, rmSync, readFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const here = dirname(fileURLToPath(import.meta.url));
const ext = join(here, '..');
const out = mkdtempSync(join(tmpdir(), 'seleasy-ext-'));

// The stubs record what activate() registers; the test drives them through globalThis.__vsc.
const VSCODE_STUB = `
const s = globalThis.__vsc;
module.exports = {
  debug: {
    registerDebugAdapterDescriptorFactory: (type, f) => { s.factories.push([type, f]); return { dispose() {} }; },
    registerDebugConfigurationProvider: (type, p) => { s.providers.push([type, p]); return { dispose() {} }; },
  },
  DebugAdapterInlineImplementation: class { constructor(impl) { this.impl = impl; } },
  window: { get activeTextEditor() { return s.editor; } },
  workspace: {
    getConfiguration: (sec) => ({ get: (k) => (s.config[sec] || {})[k] }),
    get workspaceFolders() { return s.folders; },
  },
};`;
const CLIENT_STUB = `
const s = globalThis.__vsc;
module.exports = {
  TransportKind: { ipc: 1 },
  LanguageClient: class {
    constructor(id, name, serverOptions, clientOptions) { s.clients.push(this); Object.assign(this, { id, name, serverOptions, clientOptions }); }
    start() { this.started = true; }
    stop() { this.stopped = true; return Promise.resolve(); }
  },
};`;
const DEBUG_STUB = `module.exports = { SeleasyDebugSession: class { constructor() { this.isSession = true; } } };`;

await build({
  entryPoints: [join(ext, 'src/extension.ts')],
  outfile: join(out, 'extension.cjs'),
  bundle: true,
  platform: 'node',
  format: 'cjs',
  logLevel: 'silent',
  plugins: [
    {
      name: 'stubs',
      setup(b) {
        const stubs = { vscode: VSCODE_STUB, 'vscode-languageclient/node': CLIENT_STUB, './seleasyDebug': DEBUG_STUB };
        b.onResolve({ filter: /^(vscode|vscode-languageclient\/node|\.\/seleasyDebug)$/ }, (a) => ({ path: a.path, namespace: 'stub' }));
        b.onLoad({ filter: /.*/, namespace: 'stub' }, (a) => ({ contents: stubs[a.path], loader: 'js' }));
      },
    },
  ],
});

let pass = 0, fail = 0;
const ok = (name, cond) => { if (cond) { pass++; console.log('  ok   ' + name); } else { fail++; console.log('  FAIL ' + name); } };

const s = (globalThis.__vsc = { factories: [], providers: [], clients: [], editor: undefined, folders: undefined, config: {} });
const require = createRequire(import.meta.url);
const extMod = require(join(out, 'extension.cjs'));
const subs = [];
const context = { subscriptions: subs, asAbsolutePath: (p) => '/ext/' + p.replace(/\\/g, '/') };

extMod.activate(context);
const client = s.clients[0];
ok('activate starts one language client over IPC on dist/server.js', s.clients.length === 1 && client.started
  && client.serverOptions.run.module === '/ext/dist/server.js' && client.serverOptions.run.transport === 1);
ok('the client serves file:// seleasy documents and syncs the seleasy settings',
  JSON.stringify(client.clientOptions.documentSelector) === JSON.stringify([{ scheme: 'file', language: 'seleasy' }])
  && client.clientOptions.synchronize.configurationSection === 'seleasy');
ok('the debug server exposes an inspector port', client.serverOptions.debug.options.execArgv.includes('--inspect=6011'));
ok('a seleasy debug adapter factory and config provider are registered and disposable',
  s.factories.length === 1 && s.factories[0][0] === 'seleasy' && s.providers.length === 1 && s.providers[0][0] === 'seleasy' && subs.length === 2);
const desc = s.factories[0][1].createDebugAdapterDescriptor();
ok('the factory returns an inline adapter wrapping a SeleasyDebugSession', desc.impl && desc.impl.isSession === true);

const resolve = (folder, config) => s.providers[0][1].resolveDebugConfiguration(folder, config);
const folder = { uri: { fsPath: '/ws' } };

s.editor = undefined;
ok('F5 with no launch.json and no editor does nothing', resolve(folder, {}) === undefined);
s.editor = { document: { languageId: 'json', uri: { fsPath: '/ws/x.json' } } };
ok('F5 with no launch.json on a non-seleasy file does nothing', resolve(folder, {}) === undefined);

s.editor = { document: { languageId: 'seleasy', uri: { fsPath: '/ws/tests/ui/login.sel' } } };
let c = resolve(folder, {});
ok('F5 on a .sel synthesizes a launch config', c.type === 'seleasy' && c.request === 'launch' && c.stopOnEntry === true && c.name === 'Debug seleasy (current file)');
ok('the test-case file is workspace-relative with forward slashes', c.testcaseFile === 'tests/ui/login.sel');
ok('gatfUrl defaults to localhost:9080 and the token to empty', c.gatfUrl === 'http://localhost:9080' && c.gatfToken === '');
ok('workspaceRoot comes from the folder', c.workspaceRoot === '/ws');

s.config = { seleasy: { gatfUrl: 'http://gatf:8080', gatfToken: 'tkn' } };
c = resolve(undefined, { type: 'seleasy', request: 'launch', name: 'x' });
ok('settings fill gatfUrl / gatfToken', c.gatfUrl === 'http://gatf:8080' && c.gatfToken === 'tkn');
ok('no folder and no workspace: root is empty and the file stays absolute', c.workspaceRoot === '' && c.testcaseFile === '/ws/tests/ui/login.sel');

s.folders = [{ uri: { fsPath: '/ws' } }];
c = resolve(undefined, { type: 'seleasy', request: 'launch', name: 'x' });
ok('without a folder the first workspace folder is the root', c.workspaceRoot === '/ws' && c.testcaseFile === 'tests/ui/login.sel');

s.editor = { document: { languageId: 'seleasy', uri: { fsPath: '/elsewhere/a.sel' } } };
c = resolve(folder, { type: 'seleasy', request: 'launch', name: 'x' });
ok('a file outside the workspace keeps its absolute path', c.testcaseFile === '/elsewhere/a.sel');

c = resolve(folder, { type: 'seleasy', request: 'launch', name: 'x', testcaseFile: 'given.sel', gatfUrl: 'http://explicit', gatfToken: 'own' });
ok('explicit launch.json values win over settings and the active file', c.testcaseFile === 'given.sel' && c.gatfUrl === 'http://explicit' && c.gatfToken === 'own');

if (process.platform === 'win32') {
  // path.relative is the host's: only a Windows host turns C:\ paths into a relative name
  s.editor = { document: { languageId: 'seleasy', uri: { fsPath: 'C:\\ws\\ui\\a.sel' } } };
  c = resolve({ uri: { fsPath: 'C:\\ws' } }, {});
  ok('Windows paths become forward-slash relative names', c.testcaseFile === 'ui/a.sel');
}

await extMod.deactivate();
ok('deactivate stops the client', client.stopped === true);

// ---- package.json contributions the code depends on ----
const pkg = JSON.parse(readFileSync(join(ext, 'package.json'), 'utf8'));
const dbgC = pkg.contributes.debuggers.find((d) => d.type === 'seleasy');
ok('package.json declares the seleasy debugger with testcaseFile required', !!dbgC && dbgC.configurationAttributes.launch.required.includes('testcaseFile'));
const props = Object.keys(dbgC.configurationAttributes.launch.properties);
ok('every launch attribute the adapter reads is declared', ['testcaseFile', 'testCaseName', 'gatfUrl', 'gatfToken', 'stopOnEntry'].every((k) => props.includes(k)));
const cfgProps = pkg.contributes.configuration.properties;
ok('the settings the extension reads are declared with the documented defaults',
  cfgProps['seleasy.gatfUrl'].default === 'http://localhost:9080' && cfgProps['seleasy.gatfToken'].default === '' && cfgProps['seleasy.strictDiagnostics'].default === false);
ok('activation covers debugging', pkg.activationEvents.includes('onDebug') && pkg.activationEvents.includes('onDebugResolve:seleasy'));
ok('.sel files are the seleasy language with breakpoints allowed',
  pkg.contributes.languages[0].extensions.includes('.sel') && pkg.contributes.breakpoints.some((b) => b.language === 'seleasy'));
ok('the grammar and language configuration files exist', existsSync(join(ext, pkg.contributes.grammars[0].path)) && existsSync(join(ext, pkg.contributes.languages[0].configuration)));
ok('main points at the bundled client', pkg.main === './dist/extension.js');
const lc = JSON.parse(readFileSync(join(ext, 'language-configuration.json'), 'utf8'));
ok('comment tokens match the grammar (// and /* */)', lc.comments.lineComment === '//' && lc.comments.blockComment.join(' ') === '/* */');
ok('the initial launch config uses ${relativeFile}', dbgC.initialConfigurations[0].testcaseFile === '${relativeFile}');

rmSync(out, { recursive: true, force: true });
console.log(pass + ' passed, ' + fail + ' failed');
process.exit(fail ? 1 : 0);
