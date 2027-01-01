import React, {act} from 'react';
import {createRoot, type Root} from 'react-dom/client';
import {Popup} from '../Popup';
import {TableScroll} from '../TableScroll';
import {ask, askText} from '../ask';

let container: HTMLDivElement, root: Root;
async function render(element: React.ReactElement) {await act(async () => root.render(element));}
async function click(node: Element | null | undefined) {await act(async () => node!.dispatchEvent(new MouseEvent('click', {bubbles: true})));}
beforeEach(() => {
  (global as {IS_REACT_ACT_ENVIRONMENT?: boolean}).IS_REACT_ACT_ENVIRONMENT = true;
  container = document.createElement('div'); document.body.appendChild(container); root = createRoot(container);
});
afterEach(async () => {await act(async () => root.unmount()); container.remove();});

test('a popup keeps typed text on an outside press and on Escape, and closes with its button', async () => {
  const close = jest.fn();
  await render(<Popup title="Edit record" close={close}><input/></Popup>);
  const dialog = container.querySelector('dialog')!;
  const field = dialog.querySelector('input')!; field.value = 'typed';
  for (const type of ['mousedown', 'mouseup', 'click']) await act(async () => dialog.dispatchEvent(new MouseEvent(type, {bubbles: true})));
  const escape = new KeyboardEvent('keydown', {key: 'Escape', bubbles: true, cancelable: true});
  await act(async () => field.dispatchEvent(escape));
  const cancel = new Event('cancel', {cancelable: true});
  await act(async () => dialog.dispatchEvent(cancel));
  expect(escape.defaultPrevented).toBe(true);
  expect(cancel.defaultPrevented).toBe(true);
  expect(close).not.toHaveBeenCalled();
  expect(dialog.hasAttribute('open')).toBe(true);
  expect(field.value).toBe('typed');
  await click(dialog.querySelector('[aria-label="Close"]'));
  expect(close).toHaveBeenCalledTimes(1);
});

test('a popup cannot be closed while it saves', async () => {
  const close = jest.fn();
  await render(<Popup title="Edit record" close={close} busy/>);
  await click(container.querySelector('[aria-label="Close"]'));
  expect(close).not.toHaveBeenCalled();
});

test('a question resolves with the answer and leaves nothing behind', async () => {
  let yes!: Promise<boolean>, no!: Promise<boolean>, text!: Promise<string | null>;
  await act(async () => {yes = ask({title: 'Delete?', action: 'Delete'});});
  await click(document.querySelector('[data-testid="ask-confirm"]'));
  expect(await yes).toBe(true);
  await act(async () => {no = ask({title: 'Delete?', action: 'Delete'});});
  await click(document.querySelector('.cw-ask [aria-label="Close"]'));
  expect(await no).toBe(false);
  await act(async () => {text = askText({title: 'Reason', action: 'Send', field: 'Reason'});});
  const confirm = document.querySelector<HTMLButtonElement>('[data-testid="ask-confirm"]')!;
  expect(confirm.disabled).toBe(true);
  const area = document.querySelector('.cw-ask textarea')!;
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(area, ' Wrong month ');
    area.dispatchEvent(new Event('input', {bubbles: true}));
  });
  await click(confirm);
  expect(await text).toBe('Wrong month');
  expect(document.querySelector('dialog')).toBeNull();
});

test('every table value carries its column heading, also in rows that arrive later', async () => {
  const table = (names: string[]) => <TableScroll label="People"><table><thead><tr><th>Name</th><th>Action</th></tr></thead>
    <tbody>{names.map(name => <tr key={name}><td>{name}</td><td><button>View</button></td></tr>)}</tbody></table></TableScroll>;
  await render(table(['First']));
  await render(table(['First', 'Second']));
  const cells = [...container.querySelectorAll('td')];
  expect(cells.map(cell => cell.dataset.label)).toEqual(['Name', 'Action', 'Name', 'Action']);
  expect(cells[3].hasAttribute('data-actions')).toBe(true);
  expect(container.querySelector('[role="region"]')!.getAttribute('aria-label')).toBe('People');
});
