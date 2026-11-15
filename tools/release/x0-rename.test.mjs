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
// Δ229: node --test tools/release/x0-rename.test.mjs (ReleaseHygieneTest runs it when node is on PATH).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { renameText, frozenLines, skipped, run, check, thirdParty } from './x0-rename.mjs';

const SCRIPT = fileURLToPath(new URL('./x0-rename.mjs', import.meta.url));
const OLD = ['6', '0', '0'].join('.'); // spelled out so the script's own skip rule is not what keeps this file intact

function fixture(files) {
  const root = mkdtempSync(join(tmpdir(), 'x0-'));
  for (const [p, body] of Object.entries(files)) {
    mkdirSync(dirname(join(root, p)), { recursive: true });
    writeFileSync(join(root, p), Buffer.from(body, 'utf8'));
  }
  return root;
}

const BASE = {
  'pom.xml': `<project>\r\n\t<groupId>com.github.sumeetchhetri.gatf</groupId>\r\n\t<artifactId>gatf-parent</artifactId>\r\n\t<version>${OLD}</version>\r\n\t<dependency>\r\n\t\t<groupId>org.x</groupId>\r\n\t\t<artifactId>lib-x</artifactId>\r\n\t\t<version>${OLD}</version>\r\n\t</dependency>\r\n</project>\r\n`,
  'src/A.java': `// ${OLD}: Δ fix → kept bytes\r\nint v = 16.0; // 16.${OLD.slice(2)} and ${OLD}.1 and ${OLD}-fix2 stay\r\n`,
  'docs/guide/release-notes.md': `# Release notes\n\n## GATF ${OLD}\n\nSee [${OLD} release](https://x/releases/tag/${OLD}).\n\n### ${OLD}: fixes\n\n- a\n\n## GATF 5.0.0\n\n- 5.x shipped; fixed again in ${OLD} (history)\n\n## Known issues in 5.0.0\n\n- ${OLD} note in a 5.x section\n`,
  'docs/release-notes/tier-4-5.md': `# GATF ${OLD} release notes\n`,
  'docs/deltas/DELTA-1.md': `${OLD}\n`,
  'frontend/package-lock.json': `{"version": "${OLD}"}\n`,
  'vscode-extension/package.json': `{"version": "${OLD}"}\n`,
  'docs/reference/cli.md': `java -jar gatf-alldep-${OLD}.jar\n`,
  [`tools/feature-matrix/map.d/${OLD}.json`]: '{"features": []}\n',
  'run_gatf.sh': `IMG=gatf-bin:${OLD}\n`,
  'img/logo.png': `\u0000PNG ${OLD}`,
};

test('pure rename: whole versions only, third-party coordinates and the fix patch name kept, bytes kept', () => {
  const [a, n] = renameText('src/A.java', BASE['src/A.java']);
  assert.equal(n, 1);
  assert.equal(a, `// 6.0: Δ fix → kept bytes\r\nint v = 16.0; // 16.${OLD.slice(2)} and ${OLD}.1 and ${OLD}-fix2 stay\r\n`);
  const [p, m] = renameText('pom.xml', BASE['pom.xml']);
  assert.equal(m, 1, 'only the gatf-parent version');
  assert.ok(p.includes('<artifactId>gatf-parent</artifactId>\r\n\t<version>6.0</version>'));
  assert.ok(p.includes(`<artifactId>lib-x</artifactId>\r\n\t\t<version>${OLD}</version>`), 'third-party dependency untouched');
  assert.equal(renameText('x.md', `<version>${OLD}</version>`)[1], 1, 'a bare snippet with no artifactId in reach is GATF\'s');
  assert.equal(renameText('x.md', `v${OLD} and gatf-${OLD}.zip.`)[0], 'v6.0 and gatf-6.0.zip.');
});

test('verifier round: someone else\'s three-part 6.0 is kept and reported, GATF\'s is renamed', () => {
  const keep = [
    ['pom.xml', `<properties>\r\n\t<jackson.version>${OLD}</jackson.version>\r\n</properties>`],
    ['pom.xml', `<dependency>\n<groupId>org.x</groupId>\n<version>${OLD}</version>\n<artifactId>lib-x</artifactId>\n</dependency>`],
    ['package.json', `"lib": "^${OLD}", "b": "~${OLD}", "c": ">=${OLD}"`],
    ['Dockerfile', `FROM node:${OLD}`],
    ['req.txt', `foo==${OLD}`],
    ['ci.yml', `uses: x/y@v${OLD}`],
  ];
  for (const [p, t] of keep) {
    const [after, n, , kept] = renameText(p, t);
    assert.equal(n, 0, t);
    assert.equal(after, t);
    assert.equal(kept.length, t.split(OLD).length - 1, t);
  }
  const rename = [
    ['pom.xml', `<project>\n<artifactId>gatf-parent</artifactId>\n<version>${OLD}</version>\n<dependencies>\n<dependency><artifactId>lib-x</artifactId><version>1.0</version></dependency>`],
    ['pom.xml', `<dependency>\n<groupId>com.github.sumeetchhetri.gatf</groupId>\n<version>${OLD}</version>\n<artifactId>gatf-alldep-jar</artifactId>\n</dependency>`],
    ['run_gatf.sh', `IMG=gatf-bin-vnc:${OLD}`],
    ['x.md', `Release ${OLD}, see (${OLD}) and "${OLD}".`],
    ['A.java', ` * <li>${OLD}: a note</li> <b>${OLD}</b>`],
  ];
  for (const [p, t] of rename) assert.ok(renameText(p, t)[1] > 0 && !renameText(p, t)[0].includes(OLD), t);
  assert.equal(thirdParty(`gatf-worker:${OLD}`, 'gatf-worker:'.length), null);
});

test('release notes: 6.x sections renamed, 5.x sections frozen', () => {
  const lines = BASE['docs/guide/release-notes.md'].split('\n');
  const f = frozenLines(lines);
  assert.ok(!f.has(lines.indexOf(`## GATF ${OLD}`)));
  assert.ok(f.has(lines.indexOf('## GATF 5.0.0')) && f.has(lines.indexOf(`- ${OLD} note in a 5.x section`)));
  const [t, n] = renameText('docs/guide/release-notes.md', BASE['docs/guide/release-notes.md']);
  assert.equal(n, 4);
  assert.ok(t.includes('## GATF 6.0\n') && t.includes('### 6.0: fixes') && t.includes('[6.0 release](https://x/releases/tag/6.0)'));
  assert.ok(t.includes(`fixed again in ${OLD} (history)`) && t.includes(`- ${OLD} note in a 5.x section`));
});

test('history, lockfiles, the VS Code manifest and generated docs are skipped', () => {
  for (const p of ['docs/release-notes/tier-4-5.md', 'docs/deltas/DELTA-1.md', 'frontend/package-lock.json',
    'vscode-extension/package.json', 'website/versioned_docs/version-5.0/a.md', 'node_modules/x/a.js']) {
    assert.ok(skipped(p), p);
  }
  assert.ok(!skipped('docs/guide/release-notes.md') && !skipped('website/versioned_docs/version-6.0/a.md'));
  assert.equal(renameText('docs/reference/cli.md', BASE['docs/reference/cli.md'])[1], 0, 'regenerated, not edited');
});

test('run: renames, moves the three-part map fragment, keeps CRLF, is idempotent; check finds what is left', () => {
  const root = fixture(BASE);
  try {
    const logs = [];
    const dry = run(root, { dry: true, gen: false, log: (l) => logs.push(l) });
    assert.ok(dry.length >= 4 && logs.some((l) => l.startsWith('would rename  pom.xml')));
    assert.equal(readFileSync(join(root, 'pom.xml'), 'utf8'), BASE['pom.xml'], 'a dry run writes nothing');
    assert.ok(existsSync(join(root, `tools/feature-matrix/map.d/${OLD}.json`)));

    run(root, { gen: false, log: () => {} });
    const pom = readFileSync(join(root, 'pom.xml'), 'utf8');
    assert.equal(pom.split('\r\n').length, BASE['pom.xml'].split('\r\n').length, 'CRLF kept');
    assert.ok(readFileSync(join(root, 'src/A.java')).equals(Buffer.from(BASE['src/A.java'].replace(`// ${OLD}:`, '// 6.0:'), 'utf8')), 'UTF-8 bytes kept');
    assert.ok(!existsSync(join(root, `tools/feature-matrix/map.d/${OLD}.json`)) && existsSync(join(root, 'tools/feature-matrix/map.d/6.0.json')));
    assert.equal(readFileSync(join(root, 'run_gatf.sh'), 'utf8'), 'IMG=gatf-bin:6.0\n');
    assert.equal(readFileSync(join(root, 'docs/deltas/DELTA-1.md'), 'utf8'), `${OLD}\n`, 'history untouched');
    assert.equal(readFileSync(join(root, 'vscode-extension/package.json'), 'utf8'), `{"version": "${OLD}"}\n`);
    assert.ok(readFileSync(join(root, 'img/logo.png')).includes(Buffer.from(OLD)), 'binary untouched');

    assert.deepEqual(run(root, { gen: false, log: () => {} }), [], 'second run: nothing to do');
    assert.deepEqual(check(root), ['docs/reference/cli.md:1: java -jar gatf-alldep-' + OLD + '.jar'], 'only the not-regenerated page');
    writeFileSync(join(root, 'docs/reference/cli.md'), 'java -jar gatf-alldep-6.0.jar\n');
    assert.deepEqual(check(root), []);

    const ok = spawnSync(process.execPath, [SCRIPT, '--check', '--root', root]);
    assert.equal(ok.status, 0, ok.stdout.toString());
    writeFileSync(join(root, 'docs/new.md'), `Install ${OLD}\n`);
    const bad = spawnSync(process.execPath, [SCRIPT, '--check', '--root', root]);
    assert.equal(bad.status, 1);
    assert.match(bad.stdout.toString(), /docs\/new\.md:1: Install/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('in a git repo only tracked and unignored files are touched; both map names at once is an error', () => {
  const root = fixture({ ...BASE, '.gitignore': 'out/\n', 'out/x.md': `${OLD}\n`, 'tools/feature-matrix/map.d/6.0.json': '{}\n' });
  try {
    execFileSync('git', ['init', '-q'], { cwd: root });
    assert.throws(() => run(root, { gen: false, log: () => {} }), /both .*map\.d\/6\.0\.0\.json and .*map\.d\/6\.0\.json exist/);
    assert.equal(readFileSync(join(root, 'pom.xml'), 'utf8'), BASE['pom.xml'], 'refused before writing anything');
    rmSync(join(root, 'tools/feature-matrix/map.d/6.0.json'));
    const changed = run(root, { gen: false, log: () => {} });
    assert.ok(changed.includes('pom.xml') && !changed.includes('out/x.md'));
    assert.equal(readFileSync(join(root, 'out/x.md'), 'utf8'), `${OLD}\n`, 'ignored: untouched');
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});
