# Separate frontend applications

The React frontend can be built and released as three applications: site, portal and administration. They stay on one address, and every URL, page, style, API request and sign-in cookie is the same as before. Nothing is deployed. The present single build still works and is made from the same routes.

| Application | Addresses | First download, gzip |
|---|---|---|
| `site` | `/`, all public pages, `/energy/verify/*`, unknown addresses | 168 kB JavaScript, 42 kB CSS |
| `portal` | `/portal/*`, `/reviewer/*`, `/auditor/*` | 124 kB JavaScript, 42 kB CSS |
| `admin` | `/admin/*` | 124 kB JavaScript, 42 kB CSS |
| single build | all | 174 kB JavaScript, 42 kB CSS |

The split follows the address. No application is loaded inside another one at run time. The reasons are in the [plan](../phase03/microfrontends.md).

## How it works

* `frontend/src/apps/areas.json` lists the addresses of each application. `deploy/nginx-frontends.conf` makes the same choice on the server, and a test compares both.
* `frontend/src/apps/<app>/routes.tsx` holds the routes of one application. The single build (`src/index.tsx`) joins the three lists, so a route is written once.
* `frontend/src/apps/mount.tsx` starts every application with the same styles in the same order, session handling and messages.
* `frontend/src/apps/AppRouter.tsx` loads a new page when a link, redirect or `navigate()` leaves the application. Pages use `Link` and `navigate` as always and need not know who owns an address.
* The session stays in cookies. Each application asks `/api/auth/me` when it starts, and sign-in, sign-out and renewal reach the other tabs through the browser storage event `cw:session:v1`, as before. Treat its format as a contract between releases: add fields, never change their meaning.

### Who may import what

`site`, `portal` and `admin` must not import each other. `npm` packages and these folders are shared: `lib`, `context`, `theme`, `types`, `components`, `workspace`, `collaboration`, `energy` and `kyc` (except `kyc/admin`). `tests/apps-boundaries.test.cjs` follows all imports and fails with the chain that breaks the rule. The only exception is the page for unknown addresses.

For this, files moved without a change of behavior:

| Before | Now |
|---|---|
| `portal/pages/{Room,Updates,Access,Worksheet,Passport,AwardPanel,calculations}` and their styles | `collaboration/` |
| `admin/components/ui.tsx` | `components/panel/ui.tsx` |
| `energy/AuditorOnboarding.tsx` | `portal/pages/ProfessionalApply.tsx`, `energy/Credentials.tsx`, `pages/VerifyEnergyReview.tsx` |
| `App.tsx` | `apps/` |

## Build

```sh
cd frontend
npm run build:apps                       # type check, then all three into build-apps/
node scripts/build-apps.cjs admin        # only one
node scripts/changed-apps.cjs <commit>   # which applications changed since a live release
```

The result is `build-apps/_apps/<app>/<release>/`. The name of a release is the commit and a short mark of the `REACT_APP_*` settings. `-local` at its end means that the sources had uncommitted changes, so do not release it. An image build without a repository passes the commit in `CW_COMMIT`. `npm start` and `npm run build` still use the single application.

## Release and rollback

`deploy/frontends.sh` works on the folder that Nginx serves.

```sh
export CW_FRONTENDS_DIR=/var/www/climatewallah-frontends CW_PUBLIC_URL=https://example.org
deploy/frontends.sh install frontend/build-apps      # copies, nothing goes live
deploy/frontends.sh activate admin <release>
deploy/frontends.sh rollback admin
deploy/frontends.sh status
deploy/frontends.sh prune admin 5
```

* A release folder never changes. Only the link `current` of one application moves, in one step. Nginx needs no reload, and the backend and the other applications are not touched.
* `activate` refuses an incomplete release. With `CW_PUBLIC_URL` it opens the sign-in page (or the home page) and its files, and returns to the release before when that fails. Open one signed-in page by hand after a release, because the script has no account.
* The address of each file contains its release. A page that was opened before a release can therefore still load its remaining parts, as long as the older release is kept. `prune` keeps at least three, and always the live one and the one before it.
* Change the API first and the frontend after it. Remove an API field only when no kept release reads it.

In the container installation, `deploy/docker/cw build apps`, `cw release` and `cw rollback` call the same script. See [go-live](../go-live/README.md#daily-operation).

### First switch from the single build

Needs its own approval. `deploy/nginx-climatewallah.conf` and `deploy/update.sh` are unchanged and keep serving the single build.

1. Install and activate all three applications. Visitors see no change yet.
2. In the server block, replace `root`, `location /` and the static-file location by `include` of `deploy/nginx-frontends.conf`. Keep the `/api/` rule.
3. For pages that are open at that moment, add `location ^~ /static/ { root <folder of the single build>; }` and keep that folder for some days.
4. `nginx -t`, then reload. To undo the whole split, restore the former lines and reload.

After the switch `deploy/update.sh` must not be used for the frontend, because it checks the single build on the public address.

## What a visitor can notice

* Going from the website to a workspace, or back, loads a page instead of changing it in place. This takes one more request for the page and the scripts of that application on the first visit.
* A page title of the website no longer stays on top of a workspace that was opened from it. A workspace shows "ClimateWallah", as it did after a reload.
* If an assessment answer is not saved yet, "Visit website" now makes the browser ask before leaving. Before, the last seconds of typing were lost without a question.
* Back and Forward can bring a page out of the memory of the browser. A signed-in page is then loaded again, so that nobody sees the workspace of a person who has signed out. This holds for the single build too.

## Checks

| Check | Covers |
|---|---|
| `tests/apps-boundaries.test.cjs` | No application contains code of another one |
| `src/apps/__tests__` | Links, redirects and `navigate` at the border of an application |
| `tests/apps-server.cjs` | The real Nginx file and the real release script: addresses, caching, release of one application, refused and failed release, rollback |
| `tests/apps-browser.cjs` | A walk through all three in Chromium: sign-in, redirects by role, Back, page memory, and another account or sign-out in a second tab |
| `tests/budget.cjs` | First download of each application |
| `tests/accessibility.cjs`, `tests/workspace-browser.cjs` with `BUILD=build-apps` | The checks of the single build, repeated |
| `backend-java/browser` | Every journey, with the single build in front of FastAPI and the three applications in front of Java, compared step by step |
