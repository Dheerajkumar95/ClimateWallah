# Microfrontend plan

The plan of Phase 03, kept for its reasons. It is built now: [Separate frontend applications](../frontend/microfrontends.md) describes the result and how to release it. Figures here come from the Phase 03 build.

## Recommendation

Split by address into three separately built applications on the same origin. A visitor changes application with a normal page load. Do not load one application inside another at run time (module federation), and do not use iframes.

| | Split by address | Module federation |
|---|---|---|
| Rollback | Switch one folder | Switch a remote, then recheck every host that loads it |
| Shared React and session | Each application has its own copy | One copy must match every release |
| Failure | Stays inside one address area | A remote can break the page that hosts it |
| Cost | A full page load when changing application, and React downloaded once per application | Version negotiation, an extra loader and more tests |

People rarely cross from the site to a workspace, and almost never from a client to an administrator workspace, so the page load costs little.

## Why split at all

`main.js` is 362 kB gzip and every visitor of the public site downloads it. By minified size it contains about 418 kB of icons, 176 kB of administrator code and 122 kB of portal and workspace code.

Much of that can be removed without a split: `components/site/Bits.tsx` imports the whole icon set, and `App.tsx` imports several administrator and portal modules directly. **Do this first and measure again.** If release independence is not needed after that, staying with one application is a valid result.

## Boundaries

| Application | Addresses | Source today |
|---|---|---|
| `site` | `/`, public pages, `/legal/*`, `/energy/verify/:rid`, not found | `pages`, `components/site`, `context/SettingsContext` |
| `portal` | `/portal/*`, `/reviewer/*`, `/auditor/*` | `portal`, client and professional parts of `workspace` |
| `admin` | `/admin/*` | `admin`, administrator parts of `workspace` |

Client, reviewer and auditor stay in one application. They share the project room, evidence, drafts and profile, and would otherwise repeat them.

Shared packages in this repository, used at build time:

| Package | Content today | Rule |
|---|---|---|
| `@cw/session` | `lib/api`, `lib/session`, `lib/principal`, `lib/sessionPolicy`, `lib/errors`, `context/AuthContext`, `context/SessionGuard` | No page imports. The only place that may send credentials |
| `@cw/ui` | `theme`, `components/ui`, page primitives of `portal/pages/ui`, global CSS | No API calls |
| `@cw/types` | `types` | Types only |
| `@cw/collaboration` | `Room`, `Team`, `Access`, `Updates`, `Handover`, `DraftWork`, `ServiceCheckout` | Used by `portal`, `admin` and `energy` |
| `@cw/energy` | `energy` | Used by `portal` and `admin`, receives the role as a property |

Imports to untangle before a split:

* `admin` imports `portal/pages/Room` and `AwardPanel`.
* `energy` imports `Room`, `ProfessionalHeader` and `PortalAuthContext` from `portal`, and `portal` imports `AuditorOnboarding` from `energy`. This is a cycle.
* `workspace/WorkspaceDashboard` serves four roles and is imported by both `admin` and `App.tsx`.

## Shared sign-in

* Cookies stay the only credential. All applications use the same origin and the same `/api`, so no token is handed over in an address or in browser storage.
* Each application asks `/api/auth/me` when it starts. This is what a page reload does today.
* The key `cw:session:v1` in `localStorage` already tells other tabs about sign-in, sign-out and renewal, and `navigator.locks` already prevents two renewals at once. Both work across applications on one origin. Treat the event format as a contract: add fields, never change their meaning, and use a new key for a breaking change.
* `lib/session` holds its state in module memory. Exactly one copy may exist per page. Splitting by address guarantees this.
* A signed-in person who opens the area of another role is still sent home by the route guard. The server remains the authority for every request.
* Unsaved-change warnings now also cover leaving for another application. `beforeunload` handles this in the energy workspace. Check the other editors.

## Design system

* `@cw/ui` is the only source of tokens, controls and global CSS. The load order in `index.tsx` and `App.tsx` is significant and must be kept as one entry file.
* Applications take the package at a fixed version from the same commit. During the transition all three are built from one commit.
* Before an application moves, compare full-page pictures of every address with the single application, at a phone and a desktop size. `backend/java/browser` already does this for two backends and can compare two frontends in the same way.

## Routing

* Every public address stays the same. No new domain and no hash routes.
* Nginx chooses the application by its first path segment. Static files of each application live under their own prefix, for example `/_apps/admin/`, so file names can never collide. `/api/` keeps its current rule.
* Within an application React Router works as today. Links to another application become normal links. A lint rule or test must list these, because a router link to a foreign address would show the not-found page.
* Each `index.html` is served without caching. Files with a hash in their name are cached for a long time.

```nginx
# Sketch, not active configuration
location ~ ^/admin(/|$)                       { try_files $uri /_apps/admin/index.html; }
location ~ ^/(portal|reviewer|auditor)(/|$)   { try_files $uri /_apps/portal/index.html; }
location /                                    { try_files $uri /_apps/site/index.html; }
```

## Independent rollback

1. A release is an unchangeable folder, `releases/<application>/<commit>/`. A link named `current` selects it.
2. Release and rollback replace only that link, in one atomic step. Neither rebuilds anything nor touches the backend or the other applications.
3. Keep the files of at least the two previous releases, so that a page opened before the switch can still load its remaining parts.
4. A frontend may use an API change only after every backend that can serve it has the change. Removing an API field waits until no kept release reads it.
5. Each application reports its commit in a `version.json`. A smoke check after the switch opens the sign-in page and one signed-in page, and switches back when it fails.
6. The present single build stays deployable for the whole transition. Pointing Nginx back to it undoes the split for all addresses.

## Order

| Step | Content | Continue when |
|---|---|---|
| 0 | Import single icons, load administrator and portal shells on demand | `main.js` is measurably smaller and all journeys pass. Decide here whether a split is still worth it |
| 1 | Move shared code into packages, still one build | Same bundle within 1 %, same pictures, no import from one area into another |
| 2 | Build `admin` separately, serve it on a test host | Gate below. Smallest audience, so the first to move |
| 3 | Build `portal` separately | Gate below |
| 4 | `site` is what remains | Gate below, plus page titles, descriptions, canonical links and sitemap unchanged |

### Gate before any address is switched

* Strict type check, unit tests and browser journeys of every role pass.
* The first load of the application is not larger than today: at most 362 kB gzip JavaScript in the entry and 58 kB CSS. Steps 0 to 2 should set a lower limit.
* axe-core reports nothing that the single application does not report, and keyboard order and visible focus are the same.
* Sign-in, sign-out, expiry and account change are checked with two applications open in two tabs.
* A rollback was rehearsed on the test host and its time recorded.

## Open decisions

1. Is independent release of the administrator workspace needed, or is step 0 enough?
2. Is a page load between the public site and a workspace acceptable? The plan assumes yes.
3. Create React App is no longer maintained. Moving to another build tool fits best between steps 0 and 1, and needs its own approval.
