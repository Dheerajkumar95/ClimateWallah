# ClimateWallah 0.5 — Charcoal & Copper

The software now uses the selected Charcoal & Copper palette with soft
neumorphic surfaces. This is a frontend presentation update on top of the 0.4
workspaces, using the existing React, FastAPI and MongoDB application.

## Shared appearance

| Element | Treatment |
| --- | --- |
| Navigation | Charcoal sidebar, copper active item, pale readable text |
| Primary actions | Copper with a restrained raised edge and darker hover state |
| Secondary actions | Warm neutral surface with soft paired shadows |
| Forms | Recessed fields, clear labels, copper focus outline |
| Switches | Copper ON, grey OFF, pale thumb and keyboard operation |
| Cards | Warm surfaces, consistent corners and soft depth |
| Tables | Flat rows within a raised container, internal horizontal scrolling |
| Status | Green success, amber attention, red errors; text labels retained |

Central tokens live in `frontend/src/theme/software-theme.css`. A route-aware
body scope covers administrator, client, auditor and reviewer pages, including
portal-rendered menus and dialogs. Public website routes retain their own
branding. A small compatibility layer maps existing software utility classes
to the shared palette.

The theme covers role dashboards, year/building filters, profile and
notification controls, energy workflows, audit conversations, AI settings,
authentication screens and shared legacy administration forms and tables.
The profile and notification buttons remain matching 44px controls. Sidebar
navigation scrolls independently so its account area remains reachable.

## Billing & Payments

Payment-method settings use aligned cards with recessed fields and the shared
accessible switches. QR previews preserve the full square image. Save actions,
pricing, transaction tables and payout dialogs use the same spacing and
controls. Gateway fields use appropriate autocomplete metadata so browser login
credentials are not suggested as payment keys.

Billing requests, calculations, save payloads and payment handlers are unchanged.
AI settings use the same switch without changing credential storage or requests.

## Validation

See [0.5 validation](VALIDATION_0.5.md) for the production build, role-routing
checks and real-browser acceptance results. The existing GitHub Actions
preflight remains the required integration gate.

## Installation

Use the existing configured deployment process after merging the update.
Rebuild and serve the frontend from the new revision. The generic updater at
`deploy/update.sh` still accepts deployment-specific configuration at runtime.

No database migration, reset, cleanup or demo reseed is required for this
release. Existing accounts, uploaded documents, settings and audit history
continue to use their existing backend routes. The nine presentation accounts
remain optional and are described in [DEMO_DATA.md](DEMO_DATA.md).
