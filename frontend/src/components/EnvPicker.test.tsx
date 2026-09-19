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
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import EnvPicker, { envQuery, profilesOf } from './EnvPicker';

const cfg = {
  baseUrl: 'http://localhost:8080',
  defaultProfile: 'dev',
  profiles: [
    { name: 'dev' },
    { name: 'staging', description: 'shared cluster', overrides: { baseUrl: 'https://s' } },
    { name: 'prod', protected: true },
    { name: '  ' },
    'junk',
  ],
};

describe('Δ173 EnvPicker', () => {
  it('lists declared profiles and skips malformed entries', () => {
    expect(profilesOf(cfg).map((p) => p.name)).toEqual(['dev', 'staging', 'prod']);
    expect(profilesOf(cfg)[2].protected).toBe(true);
    expect(profilesOf({})).toEqual([]);
    expect(profilesOf(null)).toEqual([]);
  });

  it('builds the env query only for a chosen profile', () => {
    expect(envQuery('')).toBe('');
    expect(envQuery(' staging ')).toBe('&env=staging');
    expect(envQuery('a&b')).toBe('&env=a%26b');
  });

  it('renders the dropdown with the default and reports a choice', async () => {
    const onChange = vi.fn();
    render(<EnvPicker value="" onChange={onChange} load={() => Promise.resolve(cfg)} />);
    const sel = await screen.findByLabelText('environment');
    expect(screen.getByText('Default (dev)')).toBeTruthy();
    expect(screen.getByText('prod (protected)')).toBeTruthy();
    fireEvent.change(sel, { target: { value: 'staging' } });
    expect(onChange).toHaveBeenCalledWith('staging');
  });

  it('renders nothing for a config without profiles', async () => {
    const load = vi.fn(() => Promise.resolve({ baseUrl: 'x' }));
    const { container } = render(<EnvPicker value="" onChange={() => {}} load={load} />);
    await waitFor(() => expect(load).toHaveBeenCalled());
    expect(container.innerHTML).toBe('');
  });

  it('drops a choice the config no longer declares', async () => {
    const onChange = vi.fn();
    render(<EnvPicker value="qa" onChange={onChange} load={() => Promise.resolve(cfg)} />);
    await waitFor(() => expect(onChange).toHaveBeenCalledWith(''));
  });
});
