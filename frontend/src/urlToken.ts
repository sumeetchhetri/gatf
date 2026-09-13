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

// Δ188: when the server prints "open /app/?token=…" (anonymous mode off loopback, or GATF_UI_TOKEN), the console
// keeps that token in sessionStorage (where the login token lives) and removes it from the address bar, so it is
// not left in history or shared by copying the URL.

export interface TokenEnv {
  href: string;
  store: (token: string) => void;
  replace: (url: string) => void;
}

/** Returns the adopted token, or null when the URL has none. */
export function adoptUrlToken(env: TokenEnv): string | null {
  let u: URL;
  try {
    u = new URL(env.href);
  } catch {
    return null;
  }
  const t = u.searchParams.get('token');
  if (!t) return null;
  env.store(t);
  u.searchParams.delete('token');
  env.replace(u.pathname + (u.search === '?' ? '' : u.search) + u.hash);
  return t;
}

/** Browser wiring; a no-op outside a browser (vitest, SSR). */
export function adoptUrlTokenFromLocation(): void {
  try {
    if (typeof window === 'undefined' || !window.location) return;
    adoptUrlToken({
      href: window.location.href,
      store: (t) => sessionStorage.setItem('token', t),
      replace: (url) => window.history.replaceState(window.history.state, '', url),
    });
  } catch {
    /* storage unavailable: the user can still log in / pass ?token= per call */
  }
}

/** `url` with `token` appended as a query parameter (no-op for an empty token). */
export function withTokenParam(url: string, token: string): string {
  if (!token) return url;
  return url + (url.indexOf('?') === -1 ? '?' : '&') + 'token=' + encodeURIComponent(token);
}
