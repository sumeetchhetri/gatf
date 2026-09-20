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
// Δ167: the OpenAPI drift report served by GET /api/drift and written by `gatf drift` (com.gatf.contract.LiveDrift,
// type "openapi-drift" v1). Field names mirror the Java writer. Missing or foreign payloads → null ("no data").

export const DRIFT_TYPE = 'openapi-drift';

export interface DriftOperation {
  operation: string;
  method: string;
  path: string;
  pointer: string;
  count?: number;
  checked?: number;
  failing?: number;
}
export interface DriftUndocumented {
  method: string;
  path: string;
  reason: string;
  count: number;
  statuses: number[];
  samples: string[];
  sources: string[];
}
export interface DriftShape extends DriftOperation {
  checked: number;
  failing: number;
  failures: Array<{ message: string; count: number }>;
  moreFailures?: number;
  checksSkipped?: number;
  notes?: string[];
}
export interface DriftSummary {
  operations: number;
  tested: number;
  untested: number;
  undocumented: number;
  shapeDrift: number;
  observations: number;
  matched: number;
  outOfScope: number;
  checked: number;
  failing: number;
  undocumentedDropped?: number;
}
export interface DriftReportDto {
  type: typeof DRIFT_TYPE;
  version: number;
  spec: string;
  title: string;
  specVersion: string;
  bases: string[];
  drift: boolean;
  summary: DriftSummary;
  untested: DriftOperation[];
  undocumented: DriftUndocumented[];
  shapes: DriftShape[];
  tested: DriftOperation[];
  read: string[];
  skipped: string[];
  /** console only: spec files the test files name in their `contract` values */
  specs?: string[];
  report?: string;
}

const isObj = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);
const arr = <T,>(v: unknown, ok: (x: unknown) => boolean): T[] => (Array.isArray(v) ? (v.filter(ok) as T[]) : []);
const strs = (v: unknown): string[] => arr<string>(v, (x) => typeof x === 'string');
const num = (v: unknown): number => (typeof v === 'number' && Number.isFinite(v) ? v : 0);
const isOp = (x: unknown) =>
  isObj(x) && typeof x.operation === 'string' && typeof x.method === 'string' && typeof x.path === 'string' && typeof x.pointer === 'string';

/** Validates and normalises a drift payload; null when it is not one (wrong type, newer major version, garbage). */
export function asDriftReport(raw: unknown): DriftReportDto | null {
  if (!isObj(raw) || raw.type !== DRIFT_TYPE || num(raw.version) !== 1 || !isObj(raw.summary)) return null;
  const s = raw.summary;
  const summary: DriftSummary = {
    operations: num(s.operations),
    tested: num(s.tested),
    untested: num(s.untested),
    undocumented: num(s.undocumented),
    shapeDrift: num(s.shapeDrift),
    observations: num(s.observations),
    matched: num(s.matched),
    outOfScope: num(s.outOfScope),
    checked: num(s.checked),
    failing: num(s.failing),
    ...(typeof s.undocumentedDropped === 'number' ? { undocumentedDropped: s.undocumentedDropped } : {}),
  };
  const undocumented = arr<Record<string, unknown>>(raw.undocumented, (x) => isObj(x) && typeof x.method === 'string' && typeof x.path === 'string').map(
    (u): DriftUndocumented => ({
      method: String(u.method),
      path: String(u.path),
      reason: typeof u.reason === 'string' ? u.reason : '',
      count: num(u.count),
      statuses: arr<number>(u.statuses, (x) => typeof x === 'number'),
      samples: strs(u.samples),
      sources: strs(u.sources),
    }),
  );
  const shapes = arr<Record<string, unknown>>(raw.shapes, isOp).map(
    (x): DriftShape => ({
      ...(x as unknown as DriftOperation),
      checked: num(x.checked),
      failing: num(x.failing),
      failures: arr<Record<string, unknown>>(x.failures, (f) => isObj(f) && typeof f.message === 'string').map((f) => ({
        message: String(f.message),
        count: num(f.count),
      })),
      ...(typeof x.moreFailures === 'number' ? { moreFailures: x.moreFailures } : {}),
      ...(typeof x.checksSkipped === 'number' ? { checksSkipped: x.checksSkipped } : {}),
      notes: strs(x.notes),
    }),
  );
  return {
    type: DRIFT_TYPE,
    version: 1,
    spec: typeof raw.spec === 'string' ? raw.spec : '',
    title: typeof raw.title === 'string' ? raw.title : '',
    specVersion: typeof raw.specVersion === 'string' ? raw.specVersion : '',
    bases: strs(raw.bases),
    drift: raw.drift === true,
    summary,
    untested: arr<DriftOperation>(raw.untested, isOp),
    undocumented,
    shapes,
    tested: arr<DriftOperation>(raw.tested, isOp),
    read: strs(raw.read),
    skipped: strs(raw.skipped),
    specs: strs(raw.specs),
    ...(typeof raw.report === 'string' ? { report: raw.report } : {}),
  };
}

/** Shapes that actually fail (an entry can carry only spec notes). */
export function failingShapes(d: DriftReportDto): DriftShape[] {
  return d.shapes.filter((s) => s.failing > 0);
}

/** Base-path display: the root is "" in the payload. */
export function fmtBases(bases: string[]): string {
  return bases.length === 0 ? '/' : bases.map((b) => (b === '' ? '/' : b)).join(', ');
}
