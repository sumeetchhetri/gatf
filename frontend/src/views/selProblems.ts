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
// Δ163p (bug 6): the save errors of a .sel file as one problem per line. A server error is
// [lineText, line, file, message, column?, compilerDetails?] (Command.GatfSelCodeParseError.details); the message is
// seleasy wording, the compiler's own text (javac) is only shown under a "details" toggle.
import type { SelParseError } from '../api';
import { normPath } from './testFilesState';

export interface SelProblem {
  file: string | null; // null: the open file (the server gave none)
  line: number | null;
  column: number | null;
  message: string;
  details: string | null;
}

const fileOf = (e: SelParseError) => (typeof e[2] === 'string' && e[2] ? normPath(e[2]) : null);

export function selProblems(errors: SelParseError[]): SelProblem[] {
  const byKey = new Map<string, { file: string | null; line: number | null; column: number | null; msgs: string[]; det: string[] }>();
  for (const e of errors) {
    const file = fileOf(e);
    const n = Number(e[1]);
    const line = Number.isFinite(n) && n > 0 ? n : null;
    const c = Number(e[4]);
    const column = e[4] != null && Number.isFinite(c) && c > 0 ? c : null;
    const message = String(e[3] || e[2] || 'Parse error');
    const key = (file ?? '') + '\u0000' + (line ?? '');
    let p = byKey.get(key);
    if (!p) byKey.set(key, (p = { file, line, column, msgs: [], det: [] }));
    if (p.column == null && column != null) p.column = column;
    if (!p.msgs.includes(message)) p.msgs.push(message);
    // whole entries: a javac message spans lines ("cannot find symbol\n  symbol: …\n  location: …")
    if (typeof e[5] === 'string' && e[5] && !p.det.includes(e[5])) p.det.push(e[5]);
  }
  return [...byKey.values()].map((p) => ({
    file: p.file,
    line: p.line,
    column: p.column,
    message: p.msgs.join(' · '),
    details: p.det.length ? p.det.join('\n') : null,
  }));
}
