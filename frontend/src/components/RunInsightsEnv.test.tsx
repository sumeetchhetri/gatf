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
import { render, screen } from '@testing-library/react';
import RunInsights from './RunInsights';
import type { RunResults } from '../report/results';

const base: RunResults = {
  summary: { total: 1, passed: 1, failed: 0, flaky: 0, skipped: 0, durationMs: 100 },
  tests: [{ suite: 'api/ping.xml', name: 'Ping', title: 'api/ping.xml › Ping', status: 'passed', attempts: 1, durationMs: 100, startMs: 0, worker: 0 }],
};

describe('Δ173 RunInsights environment', () => {
  it('names the environment profile of the run', () => {
    render(<RunInsights data={{ ...base, summary: { ...base.summary, env: 'staging' } }} />);
    expect(screen.getByTestId('run-env')).toHaveTextContent('environment: staging');
  });

  it('shows nothing for a run without a profile', () => {
    render(<RunInsights data={base} />);
    expect(screen.queryByTestId('run-env')).toBeNull();
  });
});
