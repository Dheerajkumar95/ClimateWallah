import React, {act} from 'react';
import {createRoot, type Root} from 'react-dom/client';
import EnergyWizard from '../EnergyWizard';
import EnergyFormFields from '../EnergyFormFields';
import {api as client} from '@/lib/api';

jest.mock('@/lib/api', () => ({
  api: {get: jest.fn(), put: jest.fn(), post: jest.fn()},
  apiError: (value: unknown) => typeof value === 'string' ? value : 'Request failed',
}));
const api = client as jest.Mocked<typeof client>;

const project = {
  id: '1_Project_Site', title: 'Project and building', description: 'Building details',
  cells: {D6: {type: 'text', label: 'Building name', required: true}},
  calculated_cells: {}, fixed_cells: {},
  groups: [{id: 'identity', type: 'fields', title: 'Project identity', fields: [{cell: 'D6', label: 'Building name', required: true}]}],
};
const operations = {
  id: '2_Operations', title: 'Building operations', cells: {D6: {type: 'number', label: 'Operating days'}},
  groups: [{id: 'hours', type: 'fields', fields: [{cell: 'D6', label: 'Operating days', type: 'number'}]}],
};
const schema = {version: 1, sections: [project, operations]};
const initialForm = () => ({schema_version: 1, revision: 0, current_section: project.id, start: '2025-01',
  expected: [], calculated: {}, sections: {}, progress: {completed: 0, total: 2}});
let container: HTMLDivElement, root: Root;
const button = (label: string) => [...container.querySelectorAll('button')].find(node => node.textContent!.trim() === label);
const flush = async () => { await act(async () => {await Promise.resolve();}); };
async function click(node: Element | null | undefined) {await act(async () => {node!.dispatchEvent(new MouseEvent('click', {bubbles: true}));});}
async function enter(node: Element | null, value: string) {
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(node, value);
    node!.dispatchEvent(new Event('input', {bubbles: true}));
  });
}
async function render(element: React.ReactElement) {await act(async () => {root.render(element);}); await flush();}
function wizardProps(extra = {}) {
  return {audit: {id: 'audit-a', start: '2025-01', bills: [], expected: [], documents: []}, schema,
    user: {id: 'client-a', role: 'client'}, role: 'client', run: jest.fn(), busy: false,
    onClose: jest.fn(), onFinish: jest.fn(), onDirtyChange: jest.fn(), ...extra} as unknown as React.ComponentProps<typeof EnergyWizard>;
}
beforeEach(() => {
  (global as {IS_REACT_ACT_ENVIRONMENT?: boolean}).IS_REACT_ACT_ENVIRONMENT = true;
  jest.clearAllMocks();
  container = document.createElement('div'); document.body.appendChild(container);
  root = createRoot(container);
  api.get.mockResolvedValue({data: initialForm()});
});
afterEach(async () => {await act(async () => root.unmount()); container.remove();});

test('Save & next persists the actual draft and advances only after a successful response', async () => {
  const props = wizardProps();
  api.put.mockImplementation(async (url, payload) => ({data: {...initialForm(), revision: 1,
    current_section: operations.id, sections: {[project.id]: {...payload as object, complete: true}}}}));
  await render(<EnergyWizard {...props}/>);
  await enter(container.querySelector('[aria-label="Building name"]'), 'Aster New Wing');
  expect(props.onDirtyChange).toHaveBeenLastCalledWith(true);
  await click(button('Save & next'));
  expect(api.put).toHaveBeenCalledWith('/energy/audits/audit-a/form/1_Project_Site', expect.objectContaining({
    cells: {D6: 'Aster New Wing'}, revision: 0, complete: true, current_section: operations.id, start: '2025-01',
  }));
  expect(container.querySelector('h2')!.textContent).toBe('Building operations');
  expect(container.textContent).toContain('1 of 2 complete');
});

test('save failure keeps entered data and the current step', async () => {
  api.put.mockRejectedValue({response: {status: 400, data: {detail: 'Building name is required'}}});
  await render(<EnergyWizard {...wizardProps()}/>);
  await enter(container.querySelector('[aria-label="Building name"]'), 'Unsaved building');
  await click(button('Save & next'));
  expect(container.querySelector('h2')!.textContent).toBe('Project and building');
  expect(container.querySelector<HTMLInputElement>('[aria-label="Building name"]')!.value).toBe('Unsaved building');
  expect(container.querySelector('[role="alert"]')!.textContent).toContain('Building name is required');
  expect(container.textContent).toContain('Unsaved changes');
});

test('conflicting save does not overwrite another session or erase local edits', async () => {
  api.put.mockRejectedValue({response: {status: 409, data: {detail: 'Revision conflict'}}});
  await render(<EnergyWizard {...wizardProps()}/>);
  await enter(container.querySelector('[aria-label="Building name"]'), 'Keep this change');
  await click(button('Save draft'));
  expect(container.querySelector('[role="alert"]')!.textContent).toContain('another session');
  expect(container.querySelector<HTMLInputElement>('[aria-label="Building name"]')!.value).toBe('Keep this change');
  expect(button('Reload draft')).toBeDefined();
  expect(api.put).toHaveBeenCalledTimes(1);
});

test('reopening a draft resumes its saved section and preserves explicit zero', async () => {
  api.get.mockResolvedValue({data: {...initialForm(), current_section: operations.id,
    sections: {[operations.id]: {cells: {D6: 0}, complete: false}}}});
  await render(<EnergyWizard {...wizardProps()}/>);
  expect(container.querySelector('h2')!.textContent).toBe('Building operations');
  expect(container.querySelector<HTMLInputElement>('[aria-label="Operating days"]')!.value).toBe('0');
});

test('declining to discard edits keeps the section instead of navigating', async () => {
  await render(<EnergyWizard {...wizardProps()}/>);
  await enter(container.querySelector('[aria-label="Building name"]'), 'Keep draft');
  const target = [...container.querySelectorAll('nav button')].find(node => node.textContent!.includes('Building operations'));
  await click(target);
  expect(document.querySelector('.cw-ask')!.textContent).toContain('unsaved changes');
  await click(document.querySelector('.cw-ask [aria-label="Close"]'));
  expect(document.querySelector('.cw-ask')).toBeNull();
  expect(container.querySelector('h2')!.textContent).toBe('Project and building');
  expect(container.querySelector<HTMLInputElement>('[aria-label="Building name"]')!.value).toBe('Keep draft');
  expect(api.put).not.toHaveBeenCalled();
  await click(target);
  await click(document.querySelector('[data-testid="ask-confirm"]'));
  expect(container.querySelector('h2')!.textContent).toBe('Building operations');
});

test('read-only building details display a real zero separately from missing data and never offer inputs', async () => {
  const section = {...operations, groups: [{id: 'read', type: 'fields', fields: [
    {cell: 'D6', label: 'Operating days', type: 'number'}, {cell: 'D7', label: 'Occupancy', type: 'number'},
  ]}]};
  await render(<EnergyFormFields section={section} cells={{D6: 0}} readOnly/>);
  expect([...container.querySelectorAll('.ea-read-value')].map(node => node.textContent)).toEqual(['0', 'Not provided']);
  expect(container.querySelectorAll('input,select,textarea')).toHaveLength(0);
});
