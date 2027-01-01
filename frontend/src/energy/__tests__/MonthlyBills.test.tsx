import React, {act} from 'react';
import {createRoot, type Root} from 'react-dom/client';
import MonthlyBills from '../MonthlyBills';
import {api as client} from '@/lib/api';

jest.mock('@/lib/api', () => ({
  api: {get: jest.fn(), put: jest.fn(), post: jest.fn()},
  apiError: (value: unknown) => typeof value === 'string' ? value : 'Request failed',
}));
const api = client as jest.Mocked<typeof client>;

let container: HTMLDivElement, root: Root;
const button = (label: string) => [...container.querySelectorAll('button')].find(node => node.textContent!.trim() === label);
const field = (label: string) => [...container.querySelectorAll('label')].find(node => node.textContent!.trim() === label)?.querySelector('input');
async function render(element: React.ReactElement) {await act(async () => {root.render(element); await Promise.resolve();});}
async function click(node: Element | null | undefined) {await act(async () => node!.dispatchEvent(new MouseEvent('click', {bubbles: true})));}
async function enter(node: Element | null | undefined, value: string) {await act(async () => {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(node, value);
  node!.dispatchEvent(new Event('input', {bubbles: true}));
});}
const bill = () => ({id: 'bill-a', month: '2025-01', revision: 7, sha256: 'original-pdf-hash', confirmed: false,
  extraction_status: 'Review extraction', data: {month: '2025-01', provider: 'BESCOM', account: 'ACCOUNT-A', kwh: 100, payable: 500}});
type BillsProps = React.ComponentProps<typeof MonthlyBills>;
function propsFor(currentBill = bill(), extra = {}) {
  return {audit: {id: 'audit-a', workflow_version: 2, expected: ['2025-01'], bills: [currentBill], requests: []},
    role: 'client', user: {id: 'client-a'}, busy: false,
    run: jest.fn(async (fn: () => Promise<unknown>) => {try {return {ok: true, value: await fn()};} catch (_) {return {ok: false};}}),
    onDirtyChange: jest.fn(), ...extra} as unknown as BillsProps;
}
beforeEach(() => {
  (global as {IS_REACT_ACT_ENVIRONMENT?: boolean}).IS_REACT_ACT_ENVIRONMENT = true;
  jest.clearAllMocks();
  container = document.createElement('div'); document.body.appendChild(container); root = createRoot(container);
  URL.createObjectURL = jest.fn(() => 'blob:test-pdf'); URL.revokeObjectURL = jest.fn();
  api.put.mockResolvedValue({data: {ok: true}});
  api.get.mockResolvedValue({data: new Blob(['%PDF-test'], {type: 'application/pdf'})});
});
afterEach(async () => {await act(async () => root.unmount()); container.remove();});

test('a concurrent bill revision preserves unsaved values and blocks confirmation until explicitly reloaded', async () => {
  const props = propsFor();
  await render(<MonthlyBills {...props}/>); await click(container.querySelector('.ea-month-select'));
  await enter(field('Energy (kWh)'), '0');
  const updated = {...bill(), revision: 8, data: {...bill().data, kwh: 220}};
  await render(<MonthlyBills {...props} audit={{...props.audit, bills: [updated]}}/>);
  expect(field('Energy (kWh)')!.value).toBe('0');
  expect(container.querySelector('[role="alert"]')!.textContent).toContain('changed in another session');
  expect(button('Confirm bill values')!.disabled).toBe(true);
  expect(api.put).not.toHaveBeenCalled();
  await click(button('Reload bill values'));
  await click(document.querySelector('[data-testid="ask-confirm"]'));
  expect(field('Energy (kWh)')!.value).toBe('220');
  expect(button('Confirm bill values')!.disabled).toBe(false);
  expect(container.querySelector('[role="alert"]')).toBeNull();
});

test('confirmation submits the original file fingerprint and revision with a deliberate zero', async () => {
  const props = propsFor();
  await render(<MonthlyBills {...props}/>); await click(container.querySelector('.ea-month-select'));
  await enter(field('Energy (kWh)'), '0');
  await act(async () => container.querySelector('.ea-bill-editor')!.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true})));
  expect(api.put).toHaveBeenCalledWith('/energy/audits/audit-a/bills/bill-a', expect.objectContaining({
    sha256: 'original-pdf-hash', revision: 7, data: expect.objectContaining({month: '2025-01', kwh: '0'}),
  }));
});

test('a failed confirmation keeps the edited bill and dirty state', async () => {
  api.put.mockRejectedValue({response: {status: 409, data: {detail: 'Bill changed'}}});
  const props = propsFor();
  await render(<MonthlyBills {...props}/>); await click(container.querySelector('.ea-month-select'));
  await enter(field('Energy (kWh)'), '285');
  await act(async () => container.querySelector('.ea-bill-editor')!.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true})));
  expect(field('Energy (kWh)')!.value).toBe('285');
  expect(container.textContent).toContain('Unsaved changes');
  expect(props.onDirtyChange).toHaveBeenLastCalledWith(true);
});

test('refreshing an unchanged bill object does not erase pending edits', async () => {
  const props = propsFor();
  await render(<MonthlyBills {...props}/>); await click(container.querySelector('.ea-month-select'));
  await enter(field('Energy (kWh)'), '301');
  await render(<MonthlyBills {...props} audit={{...props.audit, bills: [{...bill(), data: {...bill().data}}]}}/>);
  expect(field('Energy (kWh)')!.value).toBe('301');
  expect(button('Confirm bill values')!.disabled).toBe(false);
});

test('the original PDF closes only with its button, revokes the blob URL and restores the opening control focus', async () => {
  await render(<MonthlyBills {...propsFor()}/>);
  const opener = button('View original'); opener!.focus(); await click(opener);
  const dialog = container.querySelector('dialog')!;
  expect(dialog.getAttribute('aria-label')).toBe('Original bill for Jan 2025');
  expect(dialog.contains(document.activeElement)).toBe(true);
  const escape = new KeyboardEvent('keydown', {key: 'Escape', bubbles: true, cancelable: true});
  await act(async () => document.dispatchEvent(escape));
  expect(escape.defaultPrevented).toBe(true);
  await act(async () => dialog.dispatchEvent(new MouseEvent('mousedown', {bubbles: true})));
  await click(dialog);
  expect(container.querySelector('dialog')).toBe(dialog);
  await click(dialog.querySelector('[aria-label="Close original bill"]'));
  expect(container.querySelector('dialog')).toBeNull();
  expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:test-pdf');
  expect(document.activeElement).toBe(opener);
});
