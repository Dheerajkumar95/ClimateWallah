# ClimateWallah migration baseline

This review covers the source at PR #40, commit `4a5833fdf2a1e7917fe26c4c48442e24ab91d48d`. It authorizes no traffic, account, schema, payment or deployment changes. Rerun the checks on the combined branch after any rebase.

| Section | Deliverable | Evidence |
|---|---|---|
| 01 | Source and dependency audit | [API and collection inventory](inventory.json), [frontend module list](frontend.json), findings below |
| 02 | Feature and compatibility review | [Contract register and acceptance cases](compatibility.md) |
| 03 | Architecture decisions | [Ownership, boundaries and rollout](architecture.md#decisions) |
| 04 | High and low level design | [HLD](architecture.md#high-level-design), [LLD](architecture.md#low-level-design) |
| 05 | Repository conventions and enforcement | [Engineering guide](standards.md), [checks](../../tools/phase01), [CI](../../.github/workflows/phase01-architecture.yml) |

## Audit findings

* **Production boundary.** The existing React build calls the FastAPI application mounted by `backend/python/server.py`. The Spring applications use separate loopback defaults. Keep the current backend as the sole authority until each replacement passes its own acceptance cases.
* **API surface.** The scan finds 382 distinct HTTP method and path pairs across 19 Python handler modules, including generated admin CRUD and singleton handlers. The Spring scan finds 34 annotated operations. Twenty match Python by verb and literal path only (12 public reads, seven identity operations, one health read). The other 14 are internal operations. The 362 unmatched Python signatures remain a review queue. A single operation may cover multiple flows.
* **Frontend.** Starting from `frontend/src/index.tsx`, the TypeScript parser reached 26 TS/TSX, 117 JS/JSX and five MJS files through imports and re-exports at this baseline. [Phase 03](../phase03/README.md) converted them, so the module list now holds 148 TS/TSX files and no JavaScript. Type-only files do not count as screens. There are 65 distinct lazy targets. The router has 92 literal path attributes and 97 Route lines including index declarations. These are nested fragments, not 92 unique URLs. All seven GET definitions in `frontend/src/lib/workspace.ts` resolve to existing legacy handlers.
* **Storage.** The Java allowlist contains 65 ordinary collections and four GridFS collections across ten logical owners. The router scan sees 62 direct collection references, including two unresolved shared names. The two populations differ because factories, dynamic names, file buckets and helper calls are outside the direct reference scan.
* **Change hotspots.** `server`, `marketplace` and `portal` account for 118, 65 and 48 operations respectively. Capture request, error and side-effect fixtures before moving writes. The shared session interceptor, project permission resolver, pricing rules and upload resolver deserve explicit regression tests before changing their call sites.
* **Capacity.** Ten Java HTTP listeners are defined. The previously reported single-vCPU host has no measured headroom for this topology under load. Do not assume it can run the reactor, Python, MongoDB and queues simultaneously. Measure memory, latency, queue age and failure recovery before choosing a production footprint.

## Limits of the evidence

The scan reads source without executing FastAPI startup. It covers registered top-level routers, the energy extensions, the current admin factories and Spring MVC annotation conventions. It excludes generated framework documentation, actuator routes, gateway predicates, background processes, the separate AI worker and dynamically constructed client calls. Runtime middleware, response schemas, indexes in an actual database, deployment overrides and browser permissions require independent verification. A matching inventory does not prove behavioral parity. Existing Java rehearsal and frontend regression commands remain applicable to changes in those layers.

## How to reproduce

Use Python 3.12 and Node 24 with the checked-in frontend lockfile. Run from the repository root.

```sh
(cd frontend && npm ci --legacy-peer-deps --ignore-scripts --no-audit --no-fund)
python3 tools/phase01/audit.py
python3 -m unittest discover -s tools/phase01 -v
node tools/phase01/frontend.cjs
(cd frontend && npm run typecheck && node --test tests/session-policy.test.mjs tests/errors.test.mjs tests/principal.test.cjs tests/overview.test.cjs)
```

No database, provider key, customer data or production credentials are needed. For intentional changes, run both inventory commands with `--write`, inspect the diff, update this review and the affected contract cases, then run the normal checks without that flag. Never regenerate an expected snapshot merely to turn CI green.
