import React, {act} from 'react';
import {createRoot} from 'react-dom/client';
import {AuthProvider, useSession} from '../AuthContext';
import {api, setCsrfSession} from '@/lib/api';

jest.mock('@/lib/api', () => ({api: {get: jest.fn(), post: jest.fn()}, apiError: value => value, setCsrfSession: jest.fn()}));

const client = {id: 'client-a', role: 'client', name: 'Client A'};
const auditor = {id: 'auditor-b', role: 'auditor', name: 'Auditor B'};
let root, container;
function SessionProbe() {
  const session = useSession();
  return <div><span data-testid="principal">{session.user ? `${session.user.role}:${session.user.id}:${session.user.name}` : 'Signed out'}</span>
    <button onClick={() => session.setUser(previous => ({...previous, name: 'Updated profile'}))}>Update profile</button>
    <button onClick={() => session.login('auditor@example.test', 'test-only-password')}>Login</button>
    <button onClick={() => session.verifyOtp('client@example.test', '123456')}>Verify OTP</button>
    <button onClick={() => session.logout()}>Logout</button>
  </div>;
}
async function mount() {await act(async () => root.render(<AuthProvider><SessionProbe/></AuthProvider>));}
async function click(label) {await act(async () => [...container.querySelectorAll('button')].find(node => node.textContent === label).click());}
beforeEach(() => {
  global.IS_REACT_ACT_ENVIRONMENT = true;
  jest.clearAllMocks();
  container = document.createElement('div'); document.body.appendChild(container);
  root = createRoot(container);
  api.get.mockResolvedValue({data: client});
  api.post.mockResolvedValue({data: auditor});
});
afterEach(async () => {await act(async () => root.unmount()); container.remove();});

test('session restoration and functional profile updates retain the same CSRF principal', async () => {
  await mount();
  expect(setCsrfSession).toHaveBeenLastCalledWith(client);
  await click('Update profile');
  expect(setCsrfSession).toHaveBeenLastCalledWith({...client, name: 'Updated profile'});
  expect(container.querySelector('[data-testid="principal"]').textContent).toBe('client:client-a:Updated profile');
});

test('an older session check cannot replace the CSRF identity after a newer login', async () => {
  let resolveOldCheck;
  api.get.mockImplementation(() => new Promise(resolve => {resolveOldCheck = resolve;}));
  await mount();
  await click('Login');
  expect(setCsrfSession).toHaveBeenLastCalledWith(auditor);
  await act(async () => resolveOldCheck({data: client}));
  expect(container.querySelector('[data-testid="principal"]').textContent).toBe('auditor:auditor-b:Auditor B');
  expect(setCsrfSession).not.toHaveBeenCalledWith(client);
});

test('OTP session changes and logout update the token-recovery identity', async () => {
  await mount();
  const verified = {...client, id: 'client-verified', name: 'Verified client'};
  api.post.mockResolvedValueOnce({data: verified});
  await click('Verify OTP');
  expect(api.post).toHaveBeenCalledWith('/auth/client/verify-otp', {email: 'client@example.test', otp: '123456'});
  expect(setCsrfSession).toHaveBeenLastCalledWith(verified);
  await click('Logout');
  expect(api.post).toHaveBeenCalledWith('/auth/logout');
  expect(setCsrfSession).toHaveBeenLastCalledWith(false);
  expect(container.querySelector('[data-testid="principal"]').textContent).toBe('Signed out');
});

test('an expired restored session clears the previous recovery identity', async () => {
  api.get.mockRejectedValue({response: {status: 401, data: {detail: 'Session expired'}}});
  await mount();
  expect(setCsrfSession).toHaveBeenLastCalledWith(false);
  expect(container.querySelector('[data-testid="principal"]').textContent).toBe('Signed out');
});
