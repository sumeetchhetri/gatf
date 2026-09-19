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
import { useEffect, useState } from 'react';
import { api } from '../api';

/** Δ173: one declared environment profile, as the Execute view lists it. */
export interface EnvProfileInfo {
  name: string;
  description?: string;
  protected?: boolean;
}

/** The profiles declared in an executor config (`profiles`, as GET /configure?configType=executor returns it). */
export function profilesOf(cfg: Record<string, unknown> | null | undefined): EnvProfileInfo[] {
  const raw = cfg?.profiles;
  if (!Array.isArray(raw)) return [];
  const out: EnvProfileInfo[] = [];
  for (const p of raw) {
    if (!p || typeof p !== 'object') continue;
    const o = p as Record<string, unknown>;
    if (typeof o.name !== 'string' || !o.name.trim()) continue;
    out.push({
      name: o.name.trim(),
      description: typeof o.description === 'string' ? o.description : undefined,
      protected: o.protected === true || o.protected === 'true',
    });
  }
  return out;
}

/** Query suffix for PUT /execute: '&env=NAME', or '' to leave the choice to GATF_ENV / defaultProfile. */
export function envQuery(env: string): string {
  return env.trim() ? '&env=' + encodeURIComponent(env.trim()) : '';
}

/**
 * Δ173: the Execute view's environment list. "Default" leaves the choice to the server (GATF_ENV, else the config's
 * defaultProfile). Renders nothing when the active config declares no profiles or cannot be read.
 */
export default function EnvPicker({
  value,
  onChange,
  disabled,
  load = () => api.configExecutor(),
}: {
  value: string;
  onChange: (name: string) => void;
  disabled?: boolean;
  load?: () => Promise<Record<string, unknown>>;
}) {
  const [profiles, setProfiles] = useState<EnvProfileInfo[]>([]);
  const [dflt, setDflt] = useState('');

  useEffect(() => {
    let live = true;
    load()
      .then((cfg) => {
        if (!live) return;
        setProfiles(profilesOf(cfg));
        setDflt(typeof cfg?.defaultProfile === 'string' ? cfg.defaultProfile : '');
      })
      .catch(() => live && setProfiles([]));
    return () => {
      live = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    // a choice that is no longer declared (another config was picked) falls back to the default
    if (value && profiles.length && !profiles.some((p) => p.name === value)) onChange('');
  }, [profiles, value, onChange]);

  if (profiles.length === 0) return null;

  return (
    <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
      <span className="muted small">Environment</span>
      <select
        className="btn ghost small"
        aria-label="environment"
        value={value}
        disabled={disabled}
        onChange={(e) => onChange(e.target.value)}
        title="Environment profile for this run (gatf test --env)"
      >
        <option value="">{dflt ? `Default (${dflt})` : 'Default'}</option>
        {profiles.map((p) => (
          <option key={p.name} value={p.name} title={p.description}>
            {p.name}
            {p.protected ? ' (protected)' : ''}
          </option>
        ))}
      </select>
    </label>
  );
}
