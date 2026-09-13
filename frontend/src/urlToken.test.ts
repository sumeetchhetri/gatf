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
import { adoptUrlToken, withTokenParam } from './urlToken';

function run(href: string) {
  const out: { stored?: string; replaced?: string } = {};
  const t = adoptUrlToken({ href, store: (v) => (out.stored = v), replace: (u) => (out.replaced = u) });
  return { t, ...out };
}

describe('adoptUrlToken (Δ188)', () => {
  it('stores the token and strips it from the address bar', () => {
    const r = run('http://127.0.0.1:9080/app/?token=abc_-123');
    expect(r.t).toBe('abc_-123');
    expect(r.stored).toBe('abc_-123');
    expect(r.replaced).toBe('/app/');
  });
  it('keeps other query parameters and the hash', () => {
    const r = run('http://h:1/app/?config=x.json&token=t%2Bv&tab=2#/reports');
    expect(r.stored).toBe('t+v');
    expect(r.replaced).toBe('/app/?config=x.json&tab=2#/reports');
  });
  it('does nothing without a token', () => {
    const r = run('http://h:1/app/?config=x');
    expect(r.t).toBeNull();
    expect(r.stored).toBeUndefined();
    expect(r.replaced).toBeUndefined();
    expect(run('not a url').t).toBeNull();
    expect(run('http://h/app/?token=').t).toBeNull();
  });
});

describe('withTokenParam', () => {
  it('appends with ? or &, encoded, and skips empty tokens', () => {
    expect(withTokenParam('ws://h/gatfjdb', 'a b')).toBe('ws://h/gatfjdb?token=a%20b');
    expect(withTokenParam('ws://h/gatfjdb?x=1', 't')).toBe('ws://h/gatfjdb?x=1&token=t');
    expect(withTokenParam('ws://h/gatfjdb', '')).toBe('ws://h/gatfjdb');
  });
});
