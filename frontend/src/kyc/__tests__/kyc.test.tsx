import React, {act} from 'react';
import {createRoot, type Root} from 'react-dom/client';
import PhoneCheck from '../PhoneCheck';
import {identityNumber, spaced, validAadhaar} from '../kyc';
import {api as client} from '@/lib/api';

jest.mock('@/lib/api', () => ({api: {post: jest.fn()}, apiError: () => 'Request failed'}));
const api = client as jest.Mocked<typeof client>;

describe('Aadhaar number', () => {
  test('finds typing mistakes with the check digit', () => {
    expect(validAadhaar('2345 6789 0124')).toBe(true);
    for (let digit = 0; digit < 10; digit += 1) if (digit !== 4) expect(validAadhaar(`23456789012${digit}`)).toBe(false);
    expect(validAadhaar('3245 6789 0124')).toBe(false);
    expect(validAadhaar('1345 6789 0124')).toBe(false);
    expect(validAadhaar('2345 6789 012')).toBe(false);
  });
  test('shows groups while typing and only the last four digits later', () => {
    expect(spaced('23456')).toBe('2345 6');
    expect(spaced('2345 6789 0124 99')).toBe('2345 6789 0124');
    expect(identityNumber({id: 'a', document_type: 'identity', label: 'ID', original_name: 'a.jpg', identity_type: 'aadhaar', number_last4: '0124'})).toBe('XXXX XXXX 0124');
  });
});

describe('mobile number', () => {
  let container: HTMLDivElement, root: Root;
  const button = (label: string) => [...document.querySelectorAll('button')].find(node => node.textContent!.trim() === label)!;
  const click = (node: Element) => act(async () => {node.dispatchEvent(new MouseEvent('click', {bubbles: true}));});
  beforeEach(() => {
    (global as {IS_REACT_ACT_ENVIRONMENT?: boolean}).IS_REACT_ACT_ENVIRONMENT = true;
    jest.clearAllMocks();
    container = document.createElement('div'); document.body.appendChild(container); root = createRoot(container);
  });
  afterEach(async () => {await act(async () => root.unmount()); container.remove();});

  test('is verified with the code from the SMS', async () => {
    const done = jest.fn();
    api.post.mockResolvedValueOnce({data: {phone: '+919876543210', wait_seconds: 60}}).mockResolvedValueOnce({data: {phone_verified: true}});
    await act(async () => root.render(<PhoneCheck phone="98765 43210" verified={false} done={done}/>));
    await click(button('Verify'));
    expect(api.post).toHaveBeenLastCalledWith('/professional/kyc/phone/code', {phone: '98765 43210'});
    expect(button('Confirm').disabled).toBe(true);
    expect(button('New code in 60 s').disabled).toBe(true);
    const input = document.querySelector<HTMLInputElement>('input[autocomplete="one-time-code"]')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, '12 34a56');
      input.dispatchEvent(new Event('input', {bubbles: true}));
    });
    await click(button('Confirm'));
    expect(api.post).toHaveBeenLastCalledWith('/professional/kyc/phone/confirm', {phone: '+919876543210', code: '123456'});
    expect(done).toHaveBeenCalledWith({phone_verified: true});
  });
  test('has no button once it is verified', async () => {
    await act(async () => root.render(<PhoneCheck phone="98765 43210" verified done={jest.fn()}/>));
    expect(container.textContent).toContain('Verified');
    expect(container.querySelector('button')).toBeNull();
  });
});
