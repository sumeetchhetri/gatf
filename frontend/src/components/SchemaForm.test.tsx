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
import { render, screen, fireEvent } from '@testing-library/react';
import SchemaForm from './SchemaForm';
import type { CfgSchema } from '../config/gatfConfigSchema';
import { executorSchema } from '../config/gatfConfigSchema';

const schema: CfgSchema = {
  type: 'object',
  properties: { baseUrl: { type: 'string' }, enabled: { type: 'boolean' } },
};
const value = { baseUrl: 'http://x', enabled: false };

describe('<SchemaForm>', () => {
  it('renders inputs bound to the value', () => {
    render(<SchemaForm schema={schema} value={value} onChange={() => {}} enums={{}} />);
    expect((screen.getByRole('textbox') as HTMLInputElement).value).toBe('http://x');
    expect((screen.getByRole('checkbox') as HTMLInputElement).checked).toBe(false);
  });

  it('calls onChange with the updated object when a string field is edited', () => {
    const onChange = vi.fn();
    render(<SchemaForm schema={schema} value={value} onChange={onChange} enums={{}} />);
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'http://y' } });
    expect(onChange).toHaveBeenCalled();
    expect(onChange.mock.calls.at(-1)![0]).toMatchObject({ baseUrl: 'http://y' });
  });

  it('renders fixed options as a select and emits the chosen option (Q3 traceMode)', () => {
    const onChange = vi.fn();
    const s: CfgSchema = { type: 'object', properties: { traceMode: { type: 'string', options: ['off', 'on', 'retain-on-failure'] } } };
    render(<SchemaForm schema={s} value={{ traceMode: 'on' }} onChange={onChange} enums={{}} />);
    const sel = screen.getByRole('combobox') as HTMLSelectElement;
    expect(sel.value).toBe('on');
    expect(Array.from(sel.options).map((o) => o.value)).toEqual(['', 'off', 'on', 'retain-on-failure']);
    fireEvent.change(sel, { target: { value: 'retain-on-failure' } });
    expect(onChange.mock.calls.at(-1)![0]).toMatchObject({ traceMode: 'retain-on-failure' });
  });

  it('calls onChange when a boolean is toggled', () => {
    const onChange = vi.fn();
    render(<SchemaForm schema={schema} value={value} onChange={onChange} enums={{}} />);
    fireEvent.click(screen.getByRole('checkbox'));
    expect(onChange).toHaveBeenCalled();
    expect(onChange.mock.calls.at(-1)![0]).toMatchObject({ enabled: true });
  });

  // Δ232: a data provider with no "enabled" key is enabled, so the form shows it checked; false stays unchecked
  it('shows a provider without "enabled" as checked, and false as unchecked', () => {
    const provNode = (executorSchema.properties!.gatfTestDataConfig as CfgSchema).properties!.providerTestDataList.items!;
    const enabledNode = provNode.properties!.enabled;
    expect(enabledNode.unsetChecked).toBe(true);
    const s: CfgSchema = { type: 'object', properties: { enabled: enabledNode } };
    const onChange = vi.fn();
    const { unmount } = render(<SchemaForm schema={s} value={{}} onChange={onChange} enums={{}} />);
    expect((screen.getByRole('checkbox') as HTMLInputElement).checked).toBe(true);
    fireEvent.click(screen.getByRole('checkbox'));
    expect(onChange.mock.calls.at(-1)![0]).toMatchObject({ enabled: false });
    unmount();
    render(<SchemaForm schema={s} value={{ enabled: false }} onChange={() => {}} enums={{}} />);
    expect((screen.getByRole('checkbox') as HTMLInputElement).checked).toBe(false);
  });

  it('keeps an unset boolean without unsetChecked unchecked', () => {
    render(<SchemaForm schema={schema} value={{ baseUrl: 'x' }} onChange={() => {}} enums={{}} />);
    expect((screen.getByRole('checkbox') as HTMLInputElement).checked).toBe(false);
  });
});
