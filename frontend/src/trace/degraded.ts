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
// Δ216: the CDP features a run turned off (com.gatf.selenium.trace.ParityMatrix.degraded: feature -> "method: why"),
// written to the trace's metadata.json and the selenium summary report as `degraded`. One line for both viewers. Pure.

/** ParityMatrix.LABELS (Java), for the features that can degrade over CDP. Unknown names show as they are. */
export const DEGRADED_LABELS: Record<string, string> = {
  NETWORK: 'Trace: network (HAR)',
  CONSOLE: 'Trace: console',
  DOM_SNAPSHOT: 'Trace: DOM snapshot',
  SCREENSHOT: 'Trace: screenshots',
  RESPONSE_BODY: 'Trace: response bodies',
  SCREENCAST: 'Trace: video (screencast)',
  METRICS: 'Trace: performance / memory metrics',
  CPU_PROFILE: 'Trace: CPU profile',
  COVERAGE: 'Trace: JS + CSS coverage',
  COVERAGE_CSS: 'Trace: CSS coverage',
  PRINT_PDF: 'Print to PDF',
  ROUTE: 'route network mocking',
  DOM_SNAPSHOT_RICH: 'Trace: styled DOM snapshot',
  CONSOLE_LOG: 'logconsole output',
  NETWORK_LOG: 'lognw output',
  TAB_TRACKING: 'New-tab tracking',
  CACHE_DISABLED: 'Browser cache disabled',
  INSECURE_CERTS: 'TLS certificate errors ignored',
  RESPONSE_CAPTURE: 'netapix response capture',
  FILE_UPLOAD: 'upload (file inputs)',
};

/** The degraded features, sorted by name, ignoring anything that is not a string map (older or hand-edited files). */
export function degradedEntries(d: unknown): Array<[string, string]> {
  if (!d || typeof d !== 'object' || Array.isArray(d)) return [];
  return Object.entries(d as Record<string, unknown>)
    .filter(([, v]) => typeof v === 'string')
    .map(([k, v]) => [k, v as string] as [string, string])
    .sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0));
}

/** A feature's label; Δ221: a distributed run's node feature is keyed `FEATURE@node` ("... on node"). */
function label(k: string): string {
  const at = k.indexOf('@');
  if (at < 0) return DEGRADED_LABELS[k] ?? k;
  const f = k.slice(0, at);
  return `${DEGRADED_LABELS[f] ?? f} on ${k.slice(at + 1)}`;
}

/**
 * One line ("CDP features off in this run: Trace: CPU profile (Profiler.start: method not found)"), or null. The Java
 * twin (com.gatf.selenium.trace.DegradedSummary.line) writes the same line in the legacy Velocity summaries.
 */
export function degradedLine(d: unknown): string | null {
  const e = degradedEntries(d);
  if (e.length === 0) return null;
  return 'CDP features off in this run: ' + e.map(([k, v]) => `${label(k)} (${v})`).join('; ');
}
