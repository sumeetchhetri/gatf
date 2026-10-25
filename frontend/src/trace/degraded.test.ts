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
import { describe, expect, it } from 'vitest';
import { degradedEntries, degradedLine } from './degraded';

describe('degraded CDP features (Δ216)', () => {
  it('is null when nothing degraded, or for junk', () => {
    expect(degradedLine(undefined)).toBeNull();
    expect(degradedLine(null)).toBeNull();
    expect(degradedLine({})).toBeNull();
    expect(degradedLine(['CPU_PROFILE'])).toBeNull();
    expect(degradedLine('CPU_PROFILE')).toBeNull();
    expect(degradedEntries({ CPU_PROFILE: 3, COVERAGE: 'Profiler.startPreciseCoverage: method not found' })).toEqual([
      ['COVERAGE', 'Profiler.startPreciseCoverage: method not found'],
    ]);
  });

  it('one line, sorted, with labels and the raw name for an unknown feature', () => {
    expect(
      degradedLine({
        NEW_THING: 'X.y: method not found',
        CPU_PROFILE: 'Profiler.start: method not found',
        NETWORK: "Network.requestWillBeSent: changed shape (no object 'request')",
      }),
    ).toBe(
      'CDP features off in this run: Trace: CPU profile (Profiler.start: method not found); ' +
        "Trace: network (HAR) (Network.requestWillBeSent: changed shape (no object 'request')); NEW_THING (X.y: method not found)",
    );
  });

  it('Δ221: a node feature (FEATURE@node, a distributed run) reads "... on node", sorted with the rest', () => {
    // the same fixture and line as DegradedSummaryTest.lineMatchesTheSpa (Java)
    expect(
      degradedLine({
        'CPU_PROFILE@node-2': 'Profiler.start: method not found',
        COVERAGE: 'Profiler.startPreciseCoverage: method not found',
        'ROUTE@node-1': 'Fetch.enable: method not found',
      }),
    ).toBe(
      'CDP features off in this run: Trace: JS + CSS coverage (Profiler.startPreciseCoverage: method not found); ' +
        'Trace: CPU profile on node-2 (Profiler.start: method not found); route network mocking on node-1 (Fetch.enable: method not found)',
    );
  });
});
