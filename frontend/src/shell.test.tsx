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
// Δ202: the console shell: auth gate (Login), hash routing to every SPA route, the More menu, the config picker,
// and the theme toggle. Heavy views are stubbed; each stub prints its name and the props the shell passes it.
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';

const probeAuth = vi.fn();
const login = vi.fn();
const configs = vi.fn();
vi.mock('./api', async (orig) => {
  const real = await orig<typeof import('./api')>();
  return {
    ...real,
    api: {
      ...real.api,
      probeAuth: () => probeAuth(),
      login: (u: string, p: string) => login(u, p),
      configs: () => configs(),
    },
  };
});
const { stub } = vi.hoisted(() => ({ stub: (name: string) => ({
  default: (p: Record<string, unknown>) => (
    <div data-testid={'view-' + name}>
      {name}
      {Object.entries(p)
        .filter(([, v]) => typeof v === 'function')
        .map(([k, v]) => (
          <button key={k} onClick={() => (v as (a: unknown) => void)(k === 'onHeal' ? { file: 'ui/healed.sel' } : 'arg-' + k)}>
            {name + '.' + k}
          </button>
        ))}
      {typeof p.traceUrl === 'string' && <span>trace={p.traceUrl}</span>}
      {typeof p.dataUrl === 'string' && <span>data={p.dataUrl}</span>}
      {typeof p.pendingOpen === 'string' && <span>open={p.pendingOpen}</span>}
      {typeof p.autoRun === 'string' && <span>autoRun={p.autoRun}</span>}
    </div>
  ),
}) }));
vi.mock('./App', () => stub('App'));
vi.mock('./views/ReportsView', () => stub('reports'));
vi.mock('./views/ReportViewer', () => stub('report'));
vi.mock('./views/ConfigView', () => stub('config'));
vi.mock('./views/TestFilesView', () => stub('testfiles'));
vi.mock('./views/ExecuteView', () => stub('execute'));
vi.mock('./views/DataSourceStats', () => stub('datasources'));
vi.mock('./views/ExtApiConfig', () => stub('integrations'));
vi.mock('./views/ImportView', () => stub('import'));
vi.mock('./views/RecordView', () => stub('record'));
vi.mock('./views/CrawlView', () => stub('crawl'));

import Shell, { viewOfHash } from './Shell';
import Nav from './components/Nav';
import ConfigPicker from './components/ConfigPicker';
import Login from './components/Login';
import { getActiveConfig, setActiveConfig } from './api';
import { getTheme, setTheme, toggleTheme, applyTheme } from './theme';
import { healStore } from './editor/heal';

const go = (hash: string) => {
  window.history.replaceState(null, '', '/app/' + hash);
};

beforeEach(async () => {
  // let a hashchange queued by the previous test's navigate() fire before this test renders
  await new Promise((r) => setTimeout(r, 0));
  probeAuth.mockReset().mockResolvedValue('ok');
  login.mockReset();
  configs.mockReset().mockResolvedValue({ configs: [{ name: 'configs/qa.xml', file: 'qa.xml', source: 'configs', size: 1, modified: 1 }] });
  sessionStorage.clear();
  setActiveConfig(null);
  go('');
});
afterEach(() => {
  setActiveConfig(null);
  go('');
});

describe('viewOfHash', () => {
  it('maps every route, ignores ?state, and falls back to Test Files', () => {
    expect(viewOfHash('')).toBe('testfiles');
    expect(viewOfHash('#/')).toBe('testfiles');
    expect(viewOfHash('#/testfiles?path=ui/a.sel')).toBe('testfiles');
    for (const v of ['reports', 'viewer', 'config', 'execute', 'datasources', 'integrations', 'import', 'record', 'crawl'])
      expect(viewOfHash('#/' + v)).toBe(v);
    expect(viewOfHash('#/nope')).toBe('testfiles');
  });
});

describe('<Shell>', () => {
  it('shows Loading… until the auth probe answers, then opens on Test Files', async () => {
    let resolve!: (v: string) => void;
    probeAuth.mockReturnValue(new Promise((r) => (resolve = r)));
    render(<Shell />);
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    await act(async () => resolve('ok'));
    expect(screen.getByTestId('view-testfiles')).toBeInTheDocument();
    expect(screen.getByTestId('nav-testfiles')).toHaveClass('on');
  });

  it('a 401 probe shows Login; signing in re-probes and renders the app', async () => {
    probeAuth.mockResolvedValueOnce('auth').mockResolvedValueOnce('ok');
    login.mockResolvedValue({ ok: true });
    render(<Shell />);
    await screen.findByText('Sign in to continue');
    fireEvent.change(screen.getAllByRole('textbox')[0], { target: { value: 'admin' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    await screen.findByTestId('view-testfiles');
    expect(probeAuth).toHaveBeenCalledTimes(2);
  });

  it('every route renders its view from the hash, and hashchange re-routes', async () => {
    const routes: [string, string][] = [
      ['#/reports', 'reports'],
      ['#/config', 'config'],
      ['#/execute', 'execute'],
      ['#/datasources', 'datasources'],
      ['#/integrations', 'integrations'],
      ['#/import', 'import'],
      ['#/record', 'record'],
      ['#/crawl', 'crawl'],
      ['#/testfiles', 'testfiles'],
    ];
    render(<Shell />);
    await screen.findByTestId('view-testfiles');
    for (const [h, v] of routes) {
      await act(async () => {
        go(h);
        window.dispatchEvent(new HashChangeEvent('hashchange'));
      });
      expect(screen.getByTestId('view-' + v)).toBeInTheDocument();
    }
    await act(async () => {
      go('#/viewer');
      window.dispatchEvent(new HashChangeEvent('hashchange'));
    });
    expect(screen.getByText('Trace Viewer')).toBeInTheDocument();
    expect(screen.getByTestId('nav-reports')).toHaveClass('on'); // the viewer is framed under Reports
    fireEvent.click(document.querySelector('.viewer-topbar button')!);
    expect(window.location.hash).toBe('#/reports');
  });

  it('?report= opens the report viewer; back goes to Reports', async () => {
    window.history.replaceState(null, '', '/app/?report=/reports/r1/x.data.json');
    render(<Shell />);
    expect(await screen.findByText('data=/reports/r1/x.data.json')).toBeInTheDocument();
    fireEvent.click(screen.getByText('report.onBack'));
    expect(screen.getByTestId('view-reports')).toBeInTheDocument();
  });

  it('?trace= opens the viewer', async () => {
    window.history.replaceState(null, '', '/app/?trace=/reports/t.zip');
    render(<Shell />);
    expect(await screen.findByText('Trace Viewer')).toBeInTheDocument();
  });

  it('Reports → open trace / open report; viewer → load run lands on Execute with autoRun', async () => {
    go('#/reports');
    render(<Shell />);
    await screen.findByTestId('view-reports');
    fireEvent.click(screen.getByText('reports.onOpenTrace'));
    expect(screen.getByText('trace=arg-onOpenTrace')).toBeInTheDocument();
    expect(window.location.hash).toBe('#/viewer');
    fireEvent.click(screen.getByText('App.onLoadRun'));
    expect(screen.getByText('autoRun=arg-onLoadRun')).toBeInTheDocument();
    fireEvent.click(screen.getByText('execute.onConsumeAutoRun'));
    expect(screen.queryByText(/autoRun=/)).toBeNull();
    fireEvent.click(screen.getByText('execute.onOpenReports'));
    fireEvent.click(screen.getByText('reports.onOpenReport'));
    expect(screen.getByText('data=arg-onOpenReport')).toBeInTheDocument();
    fireEvent.click(screen.getByText('report.onOpenTrace'));
    fireEvent.click(screen.getByTestId('nav-reports'));
    fireEvent.click(screen.getByText('reports.onOpenViewer'));
    expect(window.location.hash).toBe('#/viewer');
  });

  it('heal from the viewer stores the result and opens its file in Test Files', async () => {
    const set = vi.spyOn(healStore, 'set');
    render(<Shell />);
    await screen.findByTestId('view-testfiles');
    fireEvent.click(screen.getByText('App.onHeal'));
    expect(set).toHaveBeenCalledWith({ file: 'ui/healed.sel' });
    expect(screen.getByText('open=ui/healed.sel')).toBeInTheDocument();
    fireEvent.click(screen.getByText('testfiles.onConsumePending'));
    expect(screen.queryByText(/open=/)).toBeNull();
    set.mockRestore();
  });

  it('Record / Crawl open-in-editor and Import open-test-files navigate to Test Files', async () => {
    go('#/record');
    render(<Shell />);
    fireEvent.click(await screen.findByText('record.onOpenInEditor'));
    expect(screen.getByText('open=arg-onOpenInEditor')).toBeInTheDocument();
    go('#/crawl');
    await act(async () => window.dispatchEvent(new HashChangeEvent('hashchange')));
    fireEvent.click(screen.getByText('crawl.onOpenInEditor'));
    expect(screen.getByTestId('view-testfiles')).toBeInTheDocument();
    go('#/import');
    await act(async () => window.dispatchEvent(new HashChangeEvent('hashchange')));
    fireEvent.click(screen.getByText('import.onOpenTestFiles'));
    expect(window.location.hash).toBe('#/testfiles');
  });

  it('changing the config sets the active config and drops the stale ?path= on Test Files', async () => {
    go('#/testfiles?path=ui/a.sel');
    render(<Shell />);
    await screen.findByTestId('view-testfiles');
    const sel = await screen.findByTitle('Active gatf-config for reports and runs');
    await screen.findByRole('option', { name: 'configs/qa.xml' });
    fireEvent.change(sel, { target: { value: 'configs/qa.xml' } });
    expect(getActiveConfig()).toBe('configs/qa.xml');
    expect(window.location.hash).toBe('#/testfiles');
    fireEvent.change(sel, { target: { value: '' } });
    expect(getActiveConfig()).toBeNull();
  });

  it('navigating to the view already in the URL keeps its ?state', async () => {
    go('#/testfiles?path=ui/a.sel');
    render(<Shell />);
    fireEvent.click(await screen.findByTestId('nav-testfiles'));
    expect(window.location.hash).toBe('#/testfiles?path=ui/a.sel');
  });
});

describe('<Nav>', () => {
  it('highlights the active tab, opens More, navigates from it and closes on an outside click', async () => {
    const nav = vi.fn();
    render(<Nav active="import" onNavigate={nav} configValue="" onConfigChange={() => {}} />);
    const more = screen.getByRole('button', { name: /More/ });
    expect(more).toHaveClass('on');
    expect(more).toHaveAttribute('aria-expanded', 'false');
    fireEvent.click(more);
    expect(screen.getByRole('menu')).toBeInTheDocument();
    expect(screen.getByTestId('nav-import')).toHaveClass('on');
    fireEvent.click(screen.getByRole('menuitem', { name: 'Crawl' }));
    expect(nav).toHaveBeenCalledWith('crawl');
    expect(screen.queryByRole('menu')).toBeNull();
    fireEvent.click(more);
    fireEvent.mouseDown(screen.getByRole('menu'));
    expect(screen.getByRole('menu')).toBeInTheDocument();
    fireEvent.mouseDown(document.body);
    expect(screen.queryByRole('menu')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Execute' }));
    expect(nav).toHaveBeenCalledWith('execute');
    await screen.findByRole('option', { name: 'configs/qa.xml' });
  });

  it('the theme button flips the theme and its label', async () => {
    setTheme('dark');
    render(<Nav active="config" onNavigate={() => {}} configValue="" onConfigChange={() => {}} />);
    const btn = screen.getByLabelText('Toggle theme');
    expect(btn).toHaveAttribute('title', 'Switch to light theme');
    fireEvent.click(btn);
    expect(btn).toHaveAttribute('title', 'Switch to dark theme');
    expect(document.documentElement.getAttribute('data-theme')).toBe('light');
    await screen.findByRole('option', { name: 'configs/qa.xml' });
  });
});

describe('theme', () => {
  it('reads the stored theme, else the OS preference, and toggles', () => {
    sessionStorage.clear();
    const mm = vi.fn((q: string) => ({ matches: q.includes('light') }));
    vi.stubGlobal('matchMedia', mm);
    expect(getTheme()).toBe('light');
    mm.mockImplementation(() => ({ matches: false }));
    expect(getTheme()).toBe('dark');
    setTheme('light');
    expect(getTheme()).toBe('light');
    expect(toggleTheme()).toBe('dark');
    applyTheme('light');
    expect(document.documentElement.getAttribute('data-theme')).toBe('light');
    vi.unstubAllGlobals();
  });
});

describe('<ConfigPicker>', () => {
  it('lists the configs and reports the choice', async () => {
    const onChange = vi.fn();
    render(<ConfigPicker value="" onChange={onChange} />);
    await screen.findByRole('option', { name: 'configs/qa.xml' });
    expect(screen.getByRole('option', { name: 'Default (gatf-config)' })).toBeInTheDocument();
    fireEvent.change(screen.getByRole('combobox'), { target: { value: 'configs/qa.xml' } });
    expect(onChange).toHaveBeenCalledWith('configs/qa.xml');
  });
  it('a reply without configs lists only the default', async () => {
    configs.mockResolvedValue({});
    render(<ConfigPicker value="" onChange={() => {}} />);
    await waitFor(() => expect(configs).toHaveBeenCalled());
    expect(screen.getAllByRole('option')).toHaveLength(1);
  });
  it('hides itself against a server without /api/configs', async () => {
    configs.mockRejectedValue(new Error('HTTP 404'));
    const { container } = render(<ConfigPicker value="" onChange={() => {}} />);
    await waitFor(() => expect(container.innerHTML).toBe(''));
  });
});

describe('<Login>', () => {
  it('needs a username, submits on Enter, and shows the error', async () => {
    login.mockResolvedValue({ ok: false, error: 'Invalid username or password' });
    const onLogin = vi.fn();
    render(<Login onLogin={onLogin} />);
    const btn = screen.getByRole('button', { name: 'Sign in' });
    expect(btn).toBeDisabled();
    const [user] = screen.getAllByRole('textbox');
    const pass = document.querySelector('input[type=password]') as HTMLInputElement;
    fireEvent.keyDown(user, { key: 'Enter' });
    expect(login).not.toHaveBeenCalled();
    fireEvent.change(user, { target: { value: 'u' } });
    fireEvent.change(pass, { target: { value: 'p' } });
    fireEvent.keyDown(pass, { key: 'Enter' });
    expect(screen.getByRole('button', { name: 'Signing in…' })).toBeDisabled();
    expect(await screen.findByText('Invalid username or password')).toBeInTheDocument();
    expect(login).toHaveBeenCalledWith('u', 'p');
    expect(onLogin).not.toHaveBeenCalled();
  });
  it('falls back to "Login failed" and calls onLogin on success', async () => {
    login.mockResolvedValueOnce({ ok: false }).mockResolvedValueOnce({ ok: true });
    const onLogin = vi.fn();
    render(<Login onLogin={onLogin} />);
    fireEvent.change(screen.getAllByRole('textbox')[0], { target: { value: 'u' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByText('Login failed')).toBeInTheDocument();
    fireEvent.keyDown(screen.getAllByRole('textbox')[0], { key: 'a' });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    await waitFor(() => expect(onLogin).toHaveBeenCalled());
  });
});
