import {pageAfter, stepFrom, type EditStep, type Point} from '../editing';

const options = {color: 'red' as const, text: ' Checked ', size: .02};

test('a drag in any direction gives the same area', () => {
  const want = {action: 'hide', page: 2, boxes: [[.1, .2, .3, .4]]};
  expect(stepFrom('hide', [[.1, .2], [.4, .6]], 2, options)).toEqual(want);
  expect(stepFrom('hide', [[.4, .6], [.1, .2]], 2, options)).toEqual(want);
  expect(stepFrom('crop', [[-.5, 0], [2, 1]], 1, options)).toEqual({action: 'crop', page: 1, box: [0, 0, 1, 1]});
});

test('a click without a drag changes nothing, except for a note', () => {
  for (const tool of ['crop', 'hide', 'highlight', 'rectangle', 'ellipse', 'arrow', 'draw'] as const)
    expect(stepFrom(tool, [[.5, .5]], 1, options)).toBeNull();
  expect(stepFrom('text', [[.5, .5]], 1, options)).toEqual({action: 'text', page: 1, at: [.5, .5], text: 'Checked', size: .02, color: 'red'});
  expect(stepFrom('text', [[.5, .5]], 1, {...options, text: ' '})).toBeNull();
});

test('a long pen line stays below the limit of the server', () => {
  const line = Array.from({length: 9000}, (_, i): Point => [i / 9000, .5]);
  const step = stepFrom('draw', line, 1, options) as Extract<EditStep, {action: 'draw'}>;
  expect(step.points.length).toBeLessThanOrEqual(2000);
  expect(step.points[step.points.length - 1]).toEqual([.9999, .5]);
});

test('the shown page follows removed, moved and added pages', () => {
  expect(pageAfter([{action: 'delete', pages: [3]}], 3, 3)).toBe(2);
  expect(pageAfter([{action: 'delete', pages: [1]}], 3, 3)).toBe(2);
  expect(pageAfter([{action: 'delete', pages: [1]}], 1, 3)).toBe(1);
  expect(pageAfter([{action: 'move', page: 2, to: 1}], 2, 3)).toBe(1);
  expect(pageAfter([{action: 'insert', after: 1, file: 'x'}], 1, 1)).toBe(2);
});
