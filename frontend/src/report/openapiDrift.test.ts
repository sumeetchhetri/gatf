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
import { describe, it, expect } from 'vitest';
import { asDriftReport, failingShapes, fmtBases } from './openapiDrift';

const sample = () => ({
  type: 'openapi-drift',
  version: 1,
  spec: 'petstore-v3.yaml',
  title: 'Swagger Petstore',
  specVersion: '3.0.3',
  bases: ['/api/v3'],
  drift: true,
  summary: { operations: 10, tested: 6, untested: 4, undocumented: 1, shapeDrift: 1, observations: 12, matched: 9, outOfScope: 2, checked: 9, failing: 2 },
  untested: [{ operation: 'updatePet (PUT /pet)', method: 'PUT', path: '/pet', pointer: '/paths/~1pet/put' }],
  undocumented: [
    { method: 'GET', path: '/store/stats', reason: 'path not in the spec', count: 2, statuses: [200], samples: ['https://h/api/v3/store/stats?k=[redacted]'], sources: ['run/index.data.json'] },
  ],
  shapes: [
    { operation: 'getPetById (GET /pet/{petId})', method: 'GET', path: '/pet/{petId}', pointer: '/paths/~1pet~1{petId}/get', checked: 4, failing: 2,
      failures: [{ message: "/photoUrls: required property missing (expected 'photoUrls' present)", count: 2 }] },
    { operation: 'loginUser (GET /user/login)', method: 'GET', path: '/user/login', pointer: '/paths/~1user~1login/get', checked: 1, failing: 0, failures: [], notes: ['unresolvable $ref'] },
  ],
  tested: [],
  read: ['run/index.data.json (11 cases)'],
  skipped: [],
});

describe('asDriftReport', () => {
  it('accepts the Java payload', () => {
    const d = asDriftReport(sample());
    expect(d).not.toBeNull();
    expect(d!.summary.untested).toBe(4);
    expect(d!.undocumented[0].samples[0]).toContain('[redacted]');
    expect(failingShapes(d!).map((s) => s.operation)).toEqual(['getPetById (GET /pet/{petId})']);
  });

  it('rejects foreign or future payloads', () => {
    expect(asDriftReport(null)).toBeNull();
    expect(asDriftReport({ type: 'api-report' })).toBeNull();
    expect(asDriftReport({ ...sample(), version: 2 })).toBeNull();
    expect(asDriftReport({ ...sample(), summary: 'x' })).toBeNull();
  });

  it('drops malformed rows and defaults numbers', () => {
    const raw = { ...sample(), untested: [{ operation: 1 }, 'x', { operation: 'o', method: 'GET', path: '/p' }, sample().untested[0]], undocumented: [{ method: 'GET', path: '/a' }], summary: { untested: 'many' } };
    const d = asDriftReport(raw)!;
    expect(d.untested).toHaveLength(1);
    expect(d.undocumented[0]).toEqual({ method: 'GET', path: '/a', reason: '', count: 0, statuses: [], samples: [], sources: [] });
    expect(d.summary.untested).toBe(0);
  });

  it('formats base paths', () => {
    expect(fmtBases([])).toBe('/');
    expect(fmtBases(['/api/v1', ''])).toBe('/api/v1, /');
  });
});
