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
// Δ229: node --test tools/release/version.test.mjs (ReleaseHygieneTest runs it in the Maven build when node is on PATH).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { parse, isRelease, compare, semver, newest, newestOfLine } from './version.mjs';

const CLI = fileURLToPath(new URL('./version.mjs', import.meta.url));

test('6.0 < 6.0.1 < 6.1 < 7.0, and the 5.x releases sort below them', () => {
  const order = ['5.0.0', '5.0.1', '6.0', '6.0.1', '6.0.9', '6.0.10', '6.1', '7.0', '10.0'];
  for (let i = 0; i < order.length; i++) {
    for (let j = 0; j < order.length; j++) {
      assert.equal(compare(order[i], order[j]), Math.sign(i - j), `${order[i]} vs ${order[j]}`);
    }
  }
  assert.deepEqual([...order].reverse().sort(compare), order, 'usable as a sort comparator');
});

test('X.Y equals X.Y.0; numeric, not string order', () => {
  assert.equal(compare('7.0', '7.0.0'), 0);
  assert.equal(compare('7.0.0', '7.0'), 0);
  assert.equal(compare('5.0', '5.0.0'), 0);
  assert.equal(compare('6.10', '6.9'), 1);
  assert.equal(compare('9.0', '10.0'), -1);
  assert.deepEqual(parse('6.0'), [6, 0, 0]);
  assert.deepEqual(parse(' 6.0.1 '), [6, 0, 1]);
});

test('only release versions: no v, no suffix, no leading zeros, two or three parts', () => {
  for (const ok of ['0.1', '6.0', '6.0.1', '12.0.3', '5.0.0']) assert.ok(isRelease(ok), ok);
  for (const bad of ['v6.0', '6', '7.0.0.1', '6.0-rc1', '6.0.1-rc1', '06.0', '6.00', '7.0.01', '6..0', '6.0.', '', null, undefined, 'x6.0', '6.0\n7.0']) {
    assert.ok(!isRelease(bad), JSON.stringify(bad));
  }
  assert.throws(() => compare('6.0', 'v6.0'), /not a release version: 'v6.0'/);
  assert.throws(() => compare('latest', '6.0'), /not a release version/);
});

test('semver pads X.Y for npm and VS Code', () => {
  assert.equal(semver('6.0'), ['6', '0', '0'].join('.'));
  assert.equal(semver('6.0.1'), '6.0.1');
  assert.equal(semver('7.0'), '7.0.0');
  assert.throws(() => semver('6'), /not a release version/);
});

test('newest and newestOfLine ignore anything that is not a release', () => {
  assert.equal(newest(['5.0.1', '6.0', 'v7.0', '6.0.1-rc1', 'docs-8.0', '6.0.1']), '6.0.1');
  assert.equal(newest(['5.0.0', '5.0.1', '6.0']), '6.0', 'a two-part release beats every 5.0.x');
  assert.equal(newest([]), null);
  assert.equal(newest(['7.0', '7.0.0']), '7.0', 'same version: the first spelling wins');
  assert.equal(newest(['7.0.0', '7.0']), '7.0.0');
  assert.equal(newestOfLine('6.0', ['6.0', '6.0.1', '6.1', '7.0']), '6.0.1');
  assert.equal(newestOfLine('6.0', ['6.1', '5.0.1']), null);
  assert.equal(newestOfLine('5.0', ['5.0.0', '5.0.1', '50.0.1']), '5.0.1');
  assert.throws(() => newestOfLine('six', []), /not a release line/);
  assert.throws(() => newestOfLine('6.0.1', ['6.0.1']), /not a release line/, 'a line is X.Y');
});

test('the CLI the docs-site workflow calls', () => {
  const run = (...a) => execFileSync(process.execPath, [CLI, ...a]).toString().trim();
  assert.equal(run('newest', '5.0.0', '5.0.1', '6.0', '6.0.1', '6.1', 'v9.0'), '6.1');
  assert.equal(run('newest'), '', 'no tags: empty, the config default applies');
  assert.equal(run('semver', '7.0'), '7.0.0');
  assert.equal(run('compare', '6.0', '6.0.1'), '-1');
  assert.throws(() => execFileSync(process.execPath, [CLI, 'semver', 'v6'], { stdio: 'pipe' }), /status 2|exit code 2|Command failed/);
});
