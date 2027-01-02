import React, {act} from 'react';
import {createRoot, type Root} from 'react-dom/client';
import AuditReport from '../AuditReport';

jest.mock('@/lib/api', () => ({api: {get: jest.fn(), post: jest.fn()}, apiError: String}));
let container: HTMLDivElement, root: Root;
const months = Array.from({length: 12}, (_, i) => `2025-${String(i + 1).padStart(2, '0')}`);
type ReportProps = React.ComponentProps<typeof AuditReport>;
function audit(report: object = {status: 'not_generated'}) {
  return {id: 'one', name: 'Aster One', start: '2025-01', status: 'draft', workflow_version: 2,
    form_progress: {completed: 12, total: 12}, expected: months,
    bills: months.map(month => ({month, confirmed: true, data: {kwh: 100, payable: 1000}})), report};
}
const generated = () => ({status: 'ready', method: 'verified_calculations', generated_at: '2026-11-29T10:00:00Z',
  ai: {status: 'not_configured', message: 'Gemini is not configured. Verified calculations are available.'},
  summary: {confirmed_bills: 12, total_kwh: 1200, total_payable: 12000}, recommendations: [], missing_information: []});
async function render(value: object, role = 'client') {
  await act(async () => {root.render(<AuditReport audit={value as ReportProps['audit']} role={role} user={{role} as ReportProps['user']} run={jest.fn()} busy={false} onContinue={jest.fn()}/>);});
}
const buttons = () => [...container.querySelectorAll('button')];
beforeEach(() => {(global as {IS_REACT_ACT_ENVIRONMENT?: boolean}).IS_REACT_ACT_ENVIRONMENT = true; container = document.createElement('div'); document.body.appendChild(container); root = createRoot(container);});
afterEach(async () => {await act(async () => root.unmount()); container.remove();});

test('report download is absent before generation even when all inputs are complete', async () => {
  await render(audit());
  expect(buttons().some(node => node.textContent!.includes('Download report'))).toBe(false);
  expect(buttons().find(node => node.textContent!.includes('Generate analysis'))!.disabled).toBe(false);
});

test('incomplete sections or missing bills block generation and professional submission', async () => {
  const value = audit(); value.form_progress.completed = 11; value.bills.pop();
  await render(value);
  expect(buttons().find(node => node.textContent!.includes('Generate analysis'))!.disabled).toBe(true);
  expect(buttons().find(node => node.textContent!.includes('Submit for professional'))!.disabled).toBe(true);
  expect(container.textContent).toContain('Complete the audit inputs first');
});

test('ready calculation report offers one download and does not imply Gemini generated it', async () => {
  await render(audit(generated()));
  expect(buttons().filter(node => node.textContent!.includes('Download report'))).toHaveLength(1);
  expect(container.textContent).toContain('Gemini is not configured');
  expect([...container.querySelectorAll('h2')].some(node => node.textContent === 'AI explanation')).toBe(false);
});

test('a changed-input report stays visible as stale but cannot be downloaded', async () => {
  await render(audit({...generated(), status: 'stale'}));
  expect(container.textContent).toContain('inputs have changed');
  expect(buttons().some(node => node.textContent!.includes('Download report'))).toBe(false);
  expect(buttons().some(node => node.textContent!.includes('Generate updated report'))).toBe(true);
});

test('administrator views reports without a generation action that the API would reject', async () => {
  await render(audit(generated()), 'admin');
  expect(buttons().some(node => node.textContent!.includes('Generate'))).toBe(false);
  expect(buttons().filter(node => node.textContent!.includes('Download report'))).toHaveLength(1);
});
