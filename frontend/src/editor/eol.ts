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
// Δ243b (item 7): line endings of an open file. The editor works on \n text only (CodeMirror joins lines with \n and
// a textarea's value is \n-normalised by the browser), so a CRLF file read from disk differed from its own editor
// copy and opened "unsaved". The tab keeps the file's ending; text and draft stay \n; a save puts the ending back.

export type Eol = '\r\n' | '\n';

/** The file's line ending: CRLF when most of its line breaks are CRLF, else LF (also for a file with no break). */
export function detectEol(text: string): Eol {
  const crlf = (text.match(/\r\n/g) || []).length;
  if (crlf === 0) return '\n';
  const lf = (text.match(/\n/g) || []).length - crlf;
  return crlf >= lf ? '\r\n' : '\n';
}

/** The \n form the editor works on. */
export function toLf(text: string): string {
  return text.indexOf('\r\n') < 0 ? text : text.replace(/\r\n/g, '\n');
}

/** `text` with every line break written as `eol` (what Save sends, so a save never changes a file's endings). */
export function withEol(text: string, eol: Eol): string {
  const lf = toLf(text);
  return eol === '\r\n' ? lf.replace(/\n/g, '\r\n') : lf;
}

/** What a tab keeps for text read from the server: its ending and the \n text. */
export function splitEol(raw: string): { eol: Eol; text: string } {
  return { eol: detectEol(raw), text: toLf(raw) };
}
