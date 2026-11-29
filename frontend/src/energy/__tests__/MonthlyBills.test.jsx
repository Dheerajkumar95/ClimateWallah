import React, {act} from 'react';
import {createRoot} from 'react-dom/client';
import MonthlyBills from '../MonthlyBills';
import {api} from '@/lib/api';

jest.mock('@/lib/api', () => ({
  api: {get: jest.fn(), put: jest.fn(), post: jest.fn()},
  apiError: value => typeof value === 'string' ? value : 'Request failed',
}));

let container, root;
const button = label => [...container.querySelectorAll('button')].find(node => node.textContent.trim() === label);
const field = label => [...container.querySelectorAll('label')].find(node => node.textContent.trim() === label)?.querySelector('input');
async function render(element) {await act(async () => {root.render(element); await Promise.resolve();});}
async function click(node) {await act(async () => node.dispatchEvent(new MouseEvent('click', {bubbles: true})));}
async function enter(node, value) {await act(async () => {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(node, value);
  node.dispatchEvent(new Event('input', {bubbles: true}));
});}
const bill = () => ({id: 'bill-a', month: '2025-01', revision: 7, sha256: 'original-pdf-hash', confirmed: false,
  extraction_status: 'Review extraction', data: {month: '2025-01', provider: 'BESCOM', account: 'ACCOUNT-A', kwh: 100, payable: 500}});
function propsFor(currentBill = bill(), extra = {}) {
  return {audit: {id: 'audit-a', workflow_version: 2, expected: ['2025-01'], bills: [currentBill], requests: []},
    role: 'client', user: {id: 'client-a'}, busy: false,
    run: jest.fn(async fn => {try {return {ok: true, value: await fn()};} catch (_) {return {ok: false};}}),
    onDirtyChange: jest.fn(), ...extra};
}
beforeEach(() => {
  global.IS_REACT_ACT_ENVIRONMENT = true;
  jest.clearAllMocks();
  container = document.createElement('div'); document.body.appendChild(container); root = createRoot(container);
  window.confirm = jest.fn(() => true);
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
  expect(field('Energy (kWh)').value).toBe('0');
  expect(container.querySelector('[role="alert"]').textContent).toContain('changed in another session');
  expect(button('Confirm bill values').disabled).toBe(true);
  expect(api.put).not.toHaveBeenCalled();
  await click(button('Reload bill values'));
  expect(field('Energy (kWh)').value).toBe('220');
  expect(button('Confirm bill values').disabled).toBe(false);
  expect(container.querySelector('[role="alert"]')).toBeNull();
});

test('confirmation submits the original file fingerprint and revision with a deliberate zero', async () => {
  const props = propsFor();
  await render(<MonthlyBills {...props}/>); await click(container.querySelector('.ea-month-select'));
  await enter(field('Energy (kWh)'), '0');
  await act(async () => container.querySelector('.ea-bill-editor').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true})));
  expect(api.put).toHaveBeenCalledWith('/energy/audits/audit-a/bills/bill-a', expect.objectContaining({
    sha256: 'original-pdf-hash', revision: 7, data: expect.objectContaining({month: '2025-01', kwh: '0'}),
  }));
});

test('a failed confirmation keeps the edited bill and dirty state', async () => {
  api.put.mockRejectedValue({response: {status: 409, data: {detail: 'Bill changed'}}});
  const props = propsFor();
  await render(<MonthlyBills {...props}/>); await click(container.querySelector('.ea-month-select'));
  await enter(field('Energy (kWh)'), '285');
  await act(async () => container.querySelector('.ea-bill-editor').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true})));
  expect(field('Energy (kWh)').value).toBe('285');
  expect(container.textContent).toContain('Unsaved changes');
  expect(props.onDirtyChange).toHaveBeenLastCalledWith(true);
});

test('refreshing an unchanged bill object does not erase pending edits', async () => {
  const props = propsFor();
  await render(<MonthlyBills {...props}/>); await click(container.querySelector('.ea-month-select'));
  await enter(field('Energy (kWh)'), '301');
  await render(<MonthlyBills {...props} audit={{...props.audit, bills: [{...bill(), data: {...bill().data}}]}}/>);
  expect(field('Energy (kWh)').value).toBe('301');
  expect(button('Confirm bill values').disabled).toBe(false);
});

test('Escape closes the original PDF, revokes the blob URL and restores the opening control focus', async () => {
  await render(<MonthlyBills {...propsFor()}/>);
  const opener = button('View original'); opener.focus(); await click(opener);
  expect(container.querySelector('[role="dialog"]')).not.toBeNull();
  expect(document.activeElement.getAttribute('aria-label')).toBe('Close original bill');
  await act(async () => document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true})));
  expect(container.querySelector('[role="dialog"]')).toBeNull();
  expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:test-pdf');
  expect(document.activeElement).toBe(opener);
});
