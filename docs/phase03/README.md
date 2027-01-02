# Phase 03: strict TypeScript

The whole React application is now strict TypeScript. The work is based on PR #44. The baseline was measured at `c94bcca`; the later commits of that branch change only the browser comparison tool and are merged. It changes no page, URL, style, API request or stored record, and it is not deployed. The split into microfrontends is planned in [microfrontends.md](microfrontends.md) and not built.

## Result

| | Before | After |
|---|---|---|
| Modules reachable from the entry | 26 TS/TSX, 117 JS/JSX, 5 MJS | 148 TS/TSX |
| `allowJs` | on | off |
| Type errors in strict mode, with every file checked | 3,975 | 0 |
| Explicit `any`, `@ts-ignore`, `@ts-nocheck` | not checked | 0, and refused by CI |

* Shapes of API replies live in `frontend/src/types` (`site`, `admin`, `portal`, `collaboration`, `subscription`, `energy`).
* `tools/phase01/audit.py` now fails when a JavaScript file, an explicit `any` or a switched-off check returns to `frontend/src`.
* `@types/jest` and `@types/leaflet` are new development dependencies. No runtime dependency changed.
* Module names in `docs/phase01/frontend.json` and `docs/phase02/contract-matrix.json` follow the new file names. The set of modules that call each API operation is the same as before.

## How behavior was protected

Files were renamed and annotated, not rewritten. For each of the 208 modules, the types were erased and the remaining syntax tree was compared with the original. 203 are identical apart from numeric attributes such as `rows="3"`, which became `rows={3}`, and the removed `.mjs` import suffix. The five others:

| File | Difference |
|---|---|
| `energy/EnergyWizard.tsx` | `tabIndex="-1"` became `tabIndex={-1}`. The rendered attribute is the same |
| Three energy test files | The mocked API client has a typed alias |
| `workspace/ProfilePage.tsx` | Corrected defect, see below |

### Corrected defect

After a profile was saved, the page passed an updater function to `setUser`, which accepts only a user. The session then held a function instead of a user until `/auth/me` answered. With a slow connection the page went blank for that time. The page now passes the updated user. A browser check with a delayed reply showed a blank page before the correction and the full page after it.

## Checks

Run locally on Node 22 with the same commands as CI.

| Check | Result |
|---|---|
| `npm run typecheck` | 0 errors |
| `npm run build` | Compiled |
| Session, error, principal and overview tests | 15 of 15 passed |
| `tests-commercial.mjs` | Passed |
| `npm run test:energy` | 23 of 23 passed |
| `tests/workspace-browser.cjs` | Passed at 7 screen sizes |
| Architecture audit and its tests | Passed, 15 of 15 |

The journeys in `backend/java/browser` need both backends. They run in GitHub Actions on the pull request.

### Bundle size

| | Before | After |
|---|---|---|
| JavaScript, 67 files | 2,108,099 bytes, 612,957 gzip | 2,108,051 bytes, 612,877 gzip |
| `main.js` | 1,320,215 bytes, 361,733 gzip | 1,320,210 bytes, 361,736 gzip |
| CSS, 5 files | 288,053 bytes, 57,973 gzip | 288,053 bytes, 57,973 gzip |

### Accessibility

axe-core 4.10.3 with the WCAG 2.0 and 2.1 A and AA rules, on the build before and after:

* 21 public and sign-in addresses at 1366 and 390 pixels, with the first 12 keyboard stops of each and whether focus is visible.
* 40 states of the signed-in client, reviewer and administrator workspaces at 1366 pixels.

Both builds gave the same report. `/projects` did not render with the synthetic replies of this check in either build, so it counts as not checked here. The findings below existed before. They are listed for a decision, not corrected, because the approved scope preserves the interface.

| Rule | Where |
|---|---|
| `label`, `select-name` (critical) | Contact, booking and assessment forms, and the reassignment form of the administrator: visible labels are not linked to their fields |
| `color-contrast` (serious) | Large decorative wordmark in the public footer, some status badges, project timeline titles |
| `aria-prohibited-attr` (serious) | Month cells of the energy overview |
| `scrollable-region-focusable` (serious) | Project timeline |

Automated rules find only part of the problems. No screen reader was used.

## Limits

* API shapes come from the code that reads them. They are not generated from the backend, and a reply is not validated at run time, except the signed-in user.
* About 270 non-null assertions and 300 casts mark places where the original code relied on a value being present. They keep behavior unchanged and are the first candidates for later cleanup.
* The build still uses Create React App. Node prints a harmless module-type notice when it runs `.ts` files directly in the small tests.
