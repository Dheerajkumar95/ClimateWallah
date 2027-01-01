import React, {act} from 'react';
import type {Location, NavigateFunction} from 'react-router-dom';
import {createRoot, type Root} from 'react-dom/client';
import {TextEncoder, TextDecoder} from 'util';
import {api as client} from '@/lib/api';

global.TextEncoder = TextEncoder;
global.TextDecoder = TextDecoder;
const {MemoryRouter, useLocation, useNavigate} = require('react-router-dom');
const EnergyWorkspace = require('../EnergyWorkspace').default;

jest.mock('@/lib/api', () => ({api: {get: jest.fn(), post: jest.fn()}, apiError: (value: unknown) => value}));
jest.mock('@/context/AuthContext', () => ({useSession: () => ({user: {id: 'client-a', role: 'client'}})}));
jest.mock('../AdvancedEnergy', () => ({__esModule: true, default: () => null, ActionPlans: () => null}));
jest.mock('../AuditorOnboarding', () => ({AuditorCredentials: () => null}));
jest.mock('../EnergyTools', () => ({AuditorAdministration: () => null, ProfessionalReview: () => null, ProjectMessages: () => null, ProjectVisits: () => null, Tariffs: () => null}));
jest.mock('../AuditBuildingData', () => ({__esModule: true, default: ({audit}: {audit: {id: string}}) => <div data-testid="building-data">Building data for {audit.id}</div>}));
jest.mock('../MonthlyBills', () => ({__esModule: true, default: () => <div>Monthly bill details</div>}));
jest.mock('../AuditReport', () => ({__esModule: true, default: () => <div>Generated assessment</div>}));
jest.mock('../AuditTimeline', () => ({__esModule: true, default: () => <div>Project event history</div>}));
jest.mock('../EnergyWizard', () => ({__esModule: true, default: ({audit, onDirtyChange}: {audit: {id: string}; onDirtyChange: (dirty: boolean) => void}) => <div data-testid="wizard">Draft {audit.id}<button onClick={() => onDirtyChange(true)}>Make draft dirty</button></div>}));
const api = client as jest.Mocked<typeof client>;

const firstAudit = {id: 'audit-a', name: 'Aster One', city: 'Bengaluru', status: 'draft', start: '2025-07', expected: ['2025-07', '2026-06'], form_progress: {completed: 0, total: 12}, analysis: {confirmed_bills: 0}};
const secondAudit = {...firstAudit, id: 'audit-b', name: 'Orchid Offices', city: 'Pune', start: '2024-01', expected: ['2024-01', '2024-12'], status: 'assigned'};
let container: HTMLDivElement, root: Root, location: Location, navigate: NavigateFunction;
function LocationProbe() {location = useLocation(); navigate = useNavigate(); return null;}
const button = (label: string) => [...container.querySelectorAll('button')].find(node => node.textContent!.trim() === label);
const settle = async () => {await act(async () => {await Promise.resolve();});};
async function click(node: Element | null | undefined) {await act(async () => node!.dispatchEvent(new MouseEvent('click', {bubbles: true}))); await settle();}
async function mount(path = '/portal/energy', role = 'client') {
  await act(async () => root.render(<MemoryRouter initialEntries={[path]}><LocationProbe/><EnergyWorkspace role={role}/></MemoryRouter>));
  await settle();
}
beforeEach(() => {
  (global as {IS_REACT_ACT_ENVIRONMENT?: boolean}).IS_REACT_ACT_ENVIRONMENT = true;
  jest.clearAllMocks();
  container = document.createElement('div'); document.body.appendChild(container);
  root = createRoot(container);
  window.scrollTo = jest.fn();
  api.get.mockImplementation(async path => {
    if (path === '/energy/shared') return {data: []};
    if (path === '/energy/form-schema') return {data: {version: 1, sections: [{id:'1_Project_Site'}]}};
    if (path === '/energy/audits') return {data: [firstAudit, secondAudit]};
    if (path === '/energy/auditors') return {data: []};
    if (path === '/energy/audits/audit-a') return {data: firstAudit};
    throw new Error(`Unexpected test request: ${path}`);
  });
});
afterEach(async () => {await act(async () => root.unmount()); container.remove();});

test('opening a portfolio item replaces the list with a full detail screen and Back restores the portfolio', async () => {
  await mount();
  expect(container.querySelectorAll('.ea-portfolio-card')).toHaveLength(2);
  await click(container.querySelector('.ea-portfolio-card'));
  expect(location.search).toBe('?audit=audit-a');
  expect(container.querySelector('.ea-portfolio-grid')).toBeNull();
  expect(container.querySelector('h1')!.textContent).toBe('Aster One');
  expect(container.querySelector('[data-testid="building-data"]')).not.toBeNull();
  expect(container.querySelectorAll('.ea-primary-tabs')).toHaveLength(1);
  await click(button('AI Energy Audit'));
  expect(location.search).toBe('');
  expect(container.querySelectorAll('.ea-portfolio-card')).toHaveLength(2);
  expect(container.querySelector('[data-testid="building-data"]')).toBeNull();
});

test('existing audit deep links open the requested tab without rendering the portfolio or removed controls', async () => {
  await mount('/portal/energy?audit=audit-a&tab=bills');
  expect(container.textContent).toContain('Monthly bill details');
  expect(container.querySelector('.ea-portfolio-grid')).toBeNull();
  expect(button('Overview')).toBeUndefined();
  expect(container.textContent).not.toContain('Download preliminary report');
  expect(container.textContent).not.toContain('Building profiles');
});

test('Create opens one persisted draft even when clicked twice before the response', async () => {
  let resolveDraft: (value: unknown) => void;
  api.post.mockImplementation(() => new Promise(resolve => {resolveDraft = resolve;}));
  await mount();
  const create = button('Create AI Energy Audit');
  await act(async () => {
    create!.dispatchEvent(new MouseEvent('click', {bubbles: true}));
    create!.dispatchEvent(new MouseEvent('click', {bubbles: true}));
  });
  expect(api.post).toHaveBeenCalledTimes(1);
  expect(api.post).toHaveBeenCalledWith('/energy/drafts', {});
  await act(async () => resolveDraft({data: {id: 'audit-a'}}));
  await settle();
  expect(location.search).toBe('?audit=audit-a&edit=1');
  expect(button('Request Expert Assistance')).toBeDefined();
  expect(container.querySelector('[data-testid="wizard"]')!.textContent).toContain('Draft audit-a');
  expect(container.querySelector('.ea-portfolio-grid')).toBeNull();
});

test('reporting-year filter includes audits spanning two calendar years', async () => {
  await mount();
  const year = container.querySelector<HTMLSelectElement>('.ea-portfolio-filters select')!;
  expect([...year.options].map(option => option.value)).toEqual(['all', '2026', '2025', '2024']);
  await act(async () => {year.value = '2026'; year.dispatchEvent(new Event('change', {bubbles: true}));});
  expect(container.querySelectorAll('.ea-portfolio-card')).toHaveLength(1);
  expect(container.querySelector('.ea-portfolio-card')!.textContent).toContain('Aster One');
});

test('query navigation and browser Back retain unsaved wizard data when discard is declined', async () => {
  await mount();
  await click(container.querySelector('.ea-portfolio-card'));
  await click(button('Continue audit details'));
  await click(button('Make draft dirty'));
  await act(async () => navigate(-1));
  await settle();
  expect(document.querySelectorAll('.cw-ask')).toHaveLength(1);
  await click(document.querySelector('.cw-ask [aria-label="Close"]'));
  expect(location.search).toBe('?audit=audit-a&edit=1');
  expect(container.querySelector('[data-testid="wizard"]')).not.toBeNull();
  await act(async () => navigate(-1));
  await settle();
  await click(document.querySelector('[data-testid="ask-confirm"]'));
  await settle();
  expect(location.search).not.toContain('edit=1');
  expect(container.querySelector('[data-testid="wizard"]')).toBeNull();
});

test('a failed deep-link load provides retry and recovers without showing another project', async () => {
  const originalGet = api.get.getMockImplementation();
  let rejectOnce = true;
  api.get.mockImplementation(path => {
    if (path === '/energy/audits/audit-a' && rejectOnce) {rejectOnce = false; return Promise.reject({response: {data: {detail: 'Temporary connection error'}}});}
    return originalGet!(path);
  });
  await mount('/portal/energy?audit=audit-a');
  expect(container.textContent).toContain('Audit could not be opened');
  expect(container.querySelector('.ea-portfolio-grid')).toBeNull();
  await click(button('Retry audit'));
  expect(container.querySelector('[data-testid="building-data"]')).not.toBeNull();
  expect(container.querySelector('[role="alert"]')).toBeNull();
});

test('a shared viewer cannot open the editor, restricted bills or team settings by URL', async () => {
  const get = api.get.getMockImplementation();
  api.get.mockImplementation(path => path === '/energy/audits/audit-a'
    ? Promise.resolve({data:{...firstAudit, shared_access:{'1_Project_Site':'view'}}}) : get!(path));
  await mount('/portal/energy?audit=audit-a&edit=1&tab=bills');
  expect(container.querySelector('[data-testid="building-data"]')).not.toBeNull();
  expect(container.querySelector('[data-testid="wizard"]')).toBeNull();
  expect(button('Team & access')).toBeUndefined();
  expect(button('More tools')).toBeUndefined();
  expect(container.textContent).not.toContain('Monthly bill details');
});
