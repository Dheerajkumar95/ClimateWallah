# Interface rules of the signed-in product

They hold for the Super Admin, administrator, client, reviewer and auditor areas. The public website is not covered.

## Popups

Use `Popup` from `frontend/src/theme/Popup.tsx`, or `Panel`, `Modal`, `ConfirmDialog` and `ModalShell`, which render it. Do not write a `<dialog>` or a fixed overlay by hand.

* A popup closes only with its own buttons. A press outside and the Escape key do nothing, because both lost typed text.
* The page behind it does not scroll and does not shift.
* Three widths: `small` 460 px for a question, `medium` 720 px for a form, `large` 960 px for a record with many details. A phone uses the full width.
* The title and the close button stay visible. Long content scrolls inside. Put the actions into `footer`, so that they stay visible too.
* `busy` blocks closing while a request runs.

`ask` and `askText` in `theme/ask.tsx` replace `window.confirm` and `window.prompt`. `askDiscard` warns about unsaved changes. Only closing or reloading the tab, or a link to another application from a page without its own question, shows the warning of the browser, because browsers allow nothing else there. The prompt to sign in again cannot be closed.

## Text and tables

* Text wraps inside its box. Use `Details` or the `cw-fact` classes for a label with a value.
* Put every data table into `TableScroll`. Below 720 px of its own width a row becomes a card that names each value. Tables with many columns pass `cards` and always look so.
* A column named Action, Actions, View or Open stays visible at the right.

## Look and motion

* A page starts with `PageHead`. Buttons are `Btn` or the `cw-control` classes.
* Motion is short (under 0.3 s), follows an action, and is off when the device asks for reduced motion.

## Checks

* `frontend/src/theme/__tests__/Popup.test.tsx` covers closing, questions and table labels.
* The browser comparison answers `ask` like a browser dialog, see `confirm` in `backend/java/browser/pair.py`.
