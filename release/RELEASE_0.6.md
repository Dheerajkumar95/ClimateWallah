# ClimateWallah 0.6 — Forest Green / Semi-flat UI

## Purpose

Replace the Charcoal & Copper neumorphic treatment with the approved Forest Green
visual direction. Shared controls and surfaces now have clear borders, restrained
depth and consistent colours across every software workspace.

## Coverage

- Administrator, client, auditor and reviewer workspace shells and dashboards.
- Website/Software administration switch, navigation and account controls.
- Energy audits, bill upload/extraction, reports and AI configuration screens.
- Billing, payment gateway settings, QR/UPI controls and financial tables.
- Profiles, notifications, login, registration and password recovery.
- Existing certification and website-management screens through scoped shared tokens.

The public marketing website retains its existing theme. The theme scope is limited
to `/admin`, `/portal`, `/auditor` and `/reviewer`, including their nested routes.

## Design

| Element | Treatment |
| --- | --- |
| Sidebar | Forest green `#143B30`, light text, visible keyboard focus |
| Primary action | Forest green `#286344`, white text |
| Canvas | Soft neutral `#F5F7F3` |
| Cards and fields | White, fine borders, 8–12px corners |
| Selected/secondary surfaces | Pale sage `#EAF1E9` |
| Text | Dark green `#253A2E`, readable muted secondary text |
| Depth | Small card shadows; stronger elevation only for floating panels |

Removed paired light/dark shadows, recessed fields and decorative gradients.
Notification and profile buttons share a 44px target and 12px spacing. Controls
retain focus outlines, disabled states and semantic status colours. Portfolio
tables use the full content width, with local horizontal scrolling on phones.

## Functional scope

Existing data, authentication handlers, role permissions, calculations, API
integrations and database schemas are unchanged. No migration or demo reseed is
required. No dependency or lockfile changes are included.

## Validation

- Production build with `CI=true`.
- Existing frontend session-policy suite: 8 passing tests.
- Modified CSS and JSX parsed successfully; whitespace/diff checks passed.
- Browser inspection of sign-in and client registration screens; confirmed forest
  primary controls, white inputs, 44px control height and no inset shadows.
- Source review corrected solid-green step indicator contrast, sidebar keyboard
  focus and desktop portfolio table sizing.
- Authenticated dashboard and payment flows were not rerun in the cloud browser
  for this visual release; check these in the existing staging environment before
  production rollout.

## Deployment

After merging this release, build the frontend in the directory actually served
by nginx. For the existing VPS configuration that directory is
`/var/www/climatewallah/frontend/build`, not the parallel test checkout.

```bash
cd /var/www/climatewallah
git status --short
git pull --ff-only origin main
cd frontend
npm run build
```

Resolve any local checkout changes before pulling. The build output's JS/CSS
filenames should match those returned by the live site's HTML after deployment.
Verify the Forest Green sidebar and primary controls, reporting-year filters,
profile/notification menus and a narrow-screen layout in each role.
