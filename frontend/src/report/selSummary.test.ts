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
// Δ163p (bug 9): the run summary counts subtests, scripts and checks apart; a checkpoint row is not a subtest.
import { describe, expect, it } from 'vitest';
import type { SeleniumSummaryData } from '../api';
import { duration, outcomeOf, passRate, seconds, summarise, visible } from './selSummary';

// the run e2e/app-bugfixes-163p reproduces on the real server (ok1, chk with `pass "Heading shown"`, bad1 fails)
const REAL: SeleniumSummaryData = {
  type: 'selenium-summary', sessionId: 1, attempt: 0,
  testsMap: { local: [{ 'b10-summary.sel': { 'chrome-0': [
    ['-', 'LRun-1-1-1-1-chrome-0.html', 'FAILED', "Element not found by selector css@'#no-such' at line number 19 ", '8.320s'],
    ['ok1 (1)', 'LRun-ok1.html', 'SUCCESS', '', '0.194s'],
    ['chk (1) [Heading shown]', 'LRun-chk-h.html', 'SUCCESS', '', '0.092s'],
    ['chk (1)', 'LRun-chk.html', 'SUCCESS', '', '0.092s'],
    ['bad1 (1)', 'LRun-bad1.html', 'FAILED', "Element not found by selector css@'#no-such' at line number 19 ", '3.093s'],
  ] } }] },
};

describe('selenium run summary counts (Δ163p bug 9)', () => {
  it('counts subtests, scripts and checks apart: the checkpoint is not a second subtest', () => {
    const s = summarise(REAL);
    expect(s.subtests).toEqual({ total: 3, passed: 2, failed: 1, warned: 0, notrun: 0 }); // legacy rows: 5 total, 3 success, 2 failed
    expect(s.scripts).toEqual({ total: 1, passed: 0, failed: 1, warned: 0, notrun: 0 });
    expect(s.checks).toEqual({ total: 1, passed: 1, warned: 0 });
    expect(passRate(s).rate).toBeCloseTo(66.7, 1);
    expect(s.seconds).toBeCloseTo(8.32, 3);
    const chk = s.blocks[0].subtests.find((r) => r.name === 'chk (1)')!;
    expect(chk.checks.map((c) => c.name)).toEqual(['Heading shown']);
  });

  it("Sumeet's report: data-driven subtests with [Pass- …] checkpoints, skipped and never-run rows", () => {
    const login = 'Login (1) (username:ha@x password:p role:HOSPITAL ADMIN)';
    const s = summarise({ type: 'selenium-summary', sessionId: 2, attempt: 0, testsMap: { local: [
      { 'clinical.sel': { 'chrome-0': [
        ['-', 'a.html', 'SUCCESS', '', '422.684s'],
        ['Masters Config Popup (3)', 'b.html', 'SUCCESS', '', '3.088s'],
        [login + ' [Pass- Login Successfull]', 'c.html', 'SUCCESS', '', '6.211s'],
        [login, 'd.html', 'SUCCESS', '', '6.211s'],
        ['export', '#', 'UNKNOWN', 'Skipped (skip)', '0s'],
      ] } },
      { 'never.sel': { 'chrome-0': [['-', '#', 'UNKNOWN', '', '0s']] } },
    ] } });
    expect(s.subtests).toEqual({ total: 3, passed: 2, failed: 0, warned: 0, notrun: 1 });
    expect(s.checks.total).toBe(1);
    expect(s.blocks[0].subtests.find((r) => r.name === login)!.checks[0].name).toBe('Pass- Login Successfull');
    expect(s.scripts).toEqual({ total: 2, passed: 1, failed: 0, warned: 0, notrun: 1 });
    expect(s.blocks.map((b) => b.run)).toEqual([1, 2]);
    expect(s.blocks[0].subtests.find((r) => r.name === 'export')!.href).toBe(''); // '#' is no report
  });

  it('a row is a checkpoint only when the row it extends exists', () => {
    const s = summarise({ type: 'selenium-summary', sessionId: 3, attempt: 0, testsMap: { n: [{ 'a.sel': { c: [
      ['-', '', 'SUCCESS', '', '1s'], ['pick (1) [first]', '', 'SUCCESS', '', '1s'], ['pick (1)', '', 'FAILED', 'x', '1s'],
    ] } }] } });
    // "pick (1) [first]" IS "<pick (1)> [first]": a running row plus [..] is a checkpoint by construction
    expect(s.subtests.total).toBe(1);
    // Δ163p follow-up: not-run placeholders ("pick", "pick [first]": registered by name, never run) are never owners
    const p = summarise({ type: 'selenium-summary', sessionId: 3, attempt: 0, testsMap: { n: [{ 'a.sel': { c: [
      ['-', '', 'FAILED', 'x', '1s'], ['pick', '#', 'UNKNOWN', '', '0s'], ['pick [first]', '#', 'UNKNOWN', '', '0s'],
    ] } }] } });
    expect(p.subtests).toEqual({ total: 2, passed: 0, failed: 0, warned: 0, notrun: 2 });
    expect(p.checks.total).toBe(0);
    const t = summarise({ type: 'selenium-summary', sessionId: 3, attempt: 0, testsMap: { n: [{ 'a.sel': { c: [
      ['-', '', 'SUCCESS', '', '1s'], ['pick [first]', '', 'SUCCESS', '', '1s'],
    ] } }] } });
    expect(t.subtests.total).toBe(1); // no "pick" row: a subtest of its own
    expect(t.checks.total).toBe(0);
  });

  it('filters: failed shows failing subtests, and a script that failed outside any subtest', () => {
    const s = summarise(REAL);
    expect(visible(s.blocks[0], 'failed').rows.map((r) => r.name)).toEqual(['bad1 (1)']);
    expect(visible(s.blocks[0], 'notrun').show).toBe(false);
    const bodyFail = summarise({ type: 'selenium-summary', sessionId: 4, attempt: 0, testsMap: { n: [{ 'b.sel': { c: [
      ['-', '', 'FAILED', 'boom in the main flow', '2s'], ['ok (1)', '', 'SUCCESS', '', '1s'],
    ] } }] } });
    expect(visible(bodyFail.blocks[0], 'failed')).toEqual({ show: true, rows: [] });
    expect(visible(bodyFail.blocks[0], 'passed').rows.length).toBe(1);
  });

  it('verifier round: a failure outside any subtest is a failure; a failed run never rates 100%', () => {
    const s = summarise({ type: 'selenium-summary', sessionId: 6, attempt: 0, testsMap: { local: [{ 'm.sel': { c: [
      ['-', 'm.html', 'FAILED', "Element not found by selector css@'#no-such' at line number 9", '5s'],
      ['ok1 (1)', '', 'SUCCESS', '', '1s'], ['ok2 (1)', '', 'SUCCESS', '', '1s'],
    ] } }] } });
    expect(s.subtests).toEqual({ total: 2, passed: 2, failed: 0, warned: 0, notrun: 0 });
    expect(s.mainFailures).toBe(1);
    expect(s.blocks[0].mainFailed).toBe(true);
    expect(passRate(s)).toEqual({ rate: 66.7, passed: 2, failed: 1, warned: 0, notrun: 0 }); // base view: 100%
  });

  it('verifier round: a top-level pass ("null [msg]") is a check of the script; a warn checkpoint is a warning', () => {
    const s = summarise({ type: 'selenium-summary', sessionId: 7, attempt: 0, testsMap: { local: [{ 't.sel': { c: [
      ['-', '', 'SUCCESS', '', '4s'],
      ['null [top level ok]', '', 'SUCCESS', '', '782.000s'],
      ['a (1)', '', 'SUCCESS', '', '1s'],
      ['a (1) [soft warning]', '', 'FAILED', 'soft warning', '1s'],
    ] } }] } });
    // 6.0.0 (Sumeet): a subtest that fired a warn checkpoint is warned: not failed, not passed
    expect(s.subtests).toEqual({ total: 1, passed: 0, failed: 0, warned: 1, notrun: 0 }); // base: 3 subtests, 1 "failed"
    expect(s.warned).toBe(1);
    expect(s.blocks[0].subtests[0].warned).toBe(true);
    expect(s.checks).toEqual({ total: 2, passed: 1, warned: 1 });
    expect(s.blocks[0].scriptChecks.map((c) => [c.name, c.time])).toEqual([['top level ok', '']]);
    expect(s.seconds).toBe(4);
    expect(passRate(s).rate).toBe(0);
    expect(s.blocks[0].outcome).toBe('warned');
  });

  it("6.0.0: Sumeet's report: a subtest that fires a warn checkpoint is warned, and so is its script", () => {
    const rows: (string | null)[][] = [['-', 'r.html', 'SUCCESS', '', '135s']];
    const names = ['Masters Config Popup (3)', 'Login (1) (username: u1)', 'Masters Config Popup (8)', 'Get the Admission (1)', 'Cancel Admission (1)', 'Logout (1)', 'Login (2) (username: u2)', 'Open Coversheet (1)'];
    for (const n of names) rows.push([n, '', 'SUCCESS', '', '3s']);
    rows.push(['Login (1) (username: u1) [Pass- Login Successfull]', '', 'SUCCESS', '', '1s']);
    rows.push(['Get the Admission (1) [Pass- Admitted]', '', 'SUCCESS', '', '1s']);
    rows.push(['Cancel Admission (1) [Pass-Admission cancelled successfully]', '', 'SUCCESS', '', '1s']);
    rows.push(['Login (2) (username: u2) [Pass- Login Successfull]', '', 'SUCCESS', '', '1s']);
    rows.push(['Open Coversheet (1) [Fail - Patient is dispalying even after admission is cancelled]', '', 'FAILED', 'Fail - Patient is dispalying even after admission is cancelled', '1s']);
    const s = summarise({ type: 'selenium-summary', sessionId: 9, attempt: 0, testsMap: { local: [{ 'Bug_clinical_134874.sel': { 'chrome-0': rows as never } }] } });
    expect(s.subtests).toEqual({ total: 8, passed: 7, failed: 0, warned: 1, notrun: 0 });
    expect(s.warned).toBe(1);
    expect(s.checks).toEqual({ total: 5, passed: 4, warned: 1 });
    expect(s.scripts).toEqual({ total: 1, passed: 0, failed: 0, warned: 1, notrun: 0 });
    expect(s.blocks[0].outcome).toBe('warned');
    expect(s.blocks[0].mainFailed).toBe(false);
    expect(passRate(s)).toEqual({ rate: 87.5, passed: 7, failed: 0, warned: 1, notrun: 0 }); // warned is not passed
    expect(visible(s.blocks[0], 'warned').rows.map((r) => r.name)).toEqual(['Open Coversheet (1)']);
    expect(visible(s.blocks[0], 'failed').show).toBe(false);
  });

  it('6.0.0: the runtime records WARNED owners and PASS / WARNING checkpoints; the counts are the same', () => {
    const s = summarise({ type: 'selenium-summary', sessionId: 9, attempt: 0, testsMap: { local: [{ 'a.sel': { 'chrome-0': [
      ['-', 'r.html', 'WARNED', '', '9s'],
      ['Login (1)', '', 'SUCCESS', '', '3s'],
      ['Login (1) [Pass- Login Successfull]', '', 'PASS', '', '1s'],
      ['Open Coversheet (1)', '', 'WARNED', '', '3s'],
      ['Open Coversheet (1) [Fail - still listed]', '', 'WARNING', 'Fail - still listed', '1s'],
    ] } }] } });
    expect(s.subtests).toEqual({ total: 2, passed: 1, failed: 0, warned: 1, notrun: 0 });
    expect(s.checks).toEqual({ total: 2, passed: 1, warned: 1 });
    expect(s.blocks[0].outcome).toBe('warned');
    expect(s.blocks[0].subtests[1].checks.map((c) => [c.name, c.outcome])).toEqual([['Fail - still listed', 'failed']]);
    expect(passRate(s).rate).toBe(50);
  });

  it('6.0.0: a warn checkpoint outside any subtest makes the script warned, not a subtest', () => {
    const s = summarise({ type: 'selenium-summary', sessionId: 7, attempt: 0, testsMap: { local: [{ 't.sel': { c: [
      ['-', '', 'SUCCESS', '', '4s'],
      ['null [stock looked low]', '', 'FAILED', 'stock looked low', '1s'],
      ['a (1)', '', 'SUCCESS', '', '1s'],
    ] } }] } });
    expect(s.subtests).toEqual({ total: 1, passed: 1, failed: 0, warned: 0, notrun: 0 });
    expect(s.blocks[0].mainWarned).toBe(true);
    expect(s.blocks[0].outcome).toBe('warned');
    expect(s.mainFailures).toBe(0);
    expect(s.mainWarnedScripts).toBe(1);
    expect(passRate(s)).toEqual({ rate: 50, passed: 1, failed: 0, warned: 1, notrun: 0 });
    expect(visible(s.blocks[0], 'warned')).toEqual({ show: true, rows: [] }); // the script header shows under Warned
  });

  it('6.0.0: a hard failure in the main flow is still "outside any subtest" when a subtest only warned', () => {
    const s = summarise({ type: 'selenium-summary', sessionId: 7, attempt: 0, testsMap: { local: [{ 't.sel': { c: [
      ['-', '', 'FAILED', 'no such element: #no-such', '4s'],
      ['ok1 (1)', '', 'SUCCESS', '', '1s'],
      ['w1 (1)', '', 'SUCCESS', '', '1s'],
      ['w1 (1) [soft warning]', '', 'FAILED', 'soft warning', '1s'],
    ] } }] } });
    expect(s.subtests).toEqual({ total: 2, passed: 1, failed: 0, warned: 1, notrun: 0 });
    expect(s.blocks[0].mainFailed).toBe(true);
    expect(s.blocks[0].outcome).toBe('failed'); // a failure wins over a warned subtest
    expect(s.mainFailures).toBe(1);
    expect(passRate(s)).toEqual({ rate: 33.3, passed: 1, failed: 1, warned: 1, notrun: 0 });
  });

  it('verifier round: 10,000 subtests with 10,000 checkpoints summarise in well under a second', () => {
    const rows: (string | null)[][] = [['-', '', 'SUCCESS', '', '1s']];
    for (let i = 0; i < 10000; i++) rows.push([`s${i} (1)`, '', 'SUCCESS', '', '0.1s'], [`s${i} (1) [ok ${i}]`, '', 'SUCCESS', '', '0.1s']);
    const t0 = performance.now();
    const s = summarise({ type: 'selenium-summary', sessionId: 8, attempt: 0, testsMap: { n: [{ 'big.sel': { c: rows } }] } });
    expect(performance.now() - t0).toBeLessThan(1000); // base implementation: ~3.1s (owner scan per row)
    expect(s.subtests.total).toBe(10000);
    expect(s.checks.total).toBe(10000);
  });

  it('helpers', () => {
    expect(outcomeOf('SUCCESS')).toBe('passed');
    expect(outcomeOf('FAILED')).toBe('failed');
    expect(outcomeOf('UNKNOWN')).toBe('notrun');
    expect(outcomeOf('WARNED')).toBe('warned');
    expect(outcomeOf('DEGRADED')).toBe('warned'); // Δ234: a 6.0 pre-release sidecar
    expect(outcomeOf('WARNING')).toBe('failed'); // a warn checkpoint row
    expect(outcomeOf('PASS')).toBe('passed');
    expect(seconds('422.684s')).toBeCloseTo(422.684, 3);
    expect(seconds('n/a')).toBe(0);
    expect(duration(8.32)).toBe('8.3s');
    expect(duration(422.684)).toBe('7m 3s');
    expect(duration(7300)).toBe('2h 1m');
    expect(summarise({ type: 'selenium-summary', sessionId: 5, attempt: 0, testsMap: {} }).blocks).toEqual([]);
  });
});
