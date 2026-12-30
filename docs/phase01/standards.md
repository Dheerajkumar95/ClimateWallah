# Engineering conventions

## Repository layout

| Path | Responsibility |
|---|---|
| backend | Active FastAPI routers, application services, jobs and tests. Keep the existing import structure while routes remain active. |
| backend-java | Java 21 reactor. Each executable service owns its Maven module, configuration and tests. Keep gateway, offline migration and worker responsibilities separate. |
| frontend/src | React router, feature screens, shared controls under theme and typed clients under lib. New runtime components use TSX and utilities use TS. |
| tools/phase01 | Offline architecture review tools. Use repository-relative paths and deterministic output. |
| docs/phase01 | Decisions, acceptance criteria and reviewed snapshots. |
| .github/workflows | Reproducible checks with read-only repository access. Deployment credentials belong outside build jobs. |

## Dependency and code rules

* In a new service separate transport, application use cases, domain policy and outbound adapters as complexity warrants. Controllers validate transport input, application code resolves grants and transactions, domain code owns rules, and adapters implement storage or provider interfaces. No controller-to-controller calls or direct imports of another service's classes.
* Use constructor injection and immutable request records. Keep transport DTOs distinct from stored BSON. Use explicit validation at the trust boundary. A service may consume platform-web. Keep servlet dependencies out of the reactive gateway. Never share business repositories in platform-web.
* Keep all project reads scoped to the authenticated tenant and resource, including attachment previews and history. Use bounded projections and stable cursor ordering with a tie breaker. Review index plans on representative data. Avoid unbounded lists, per-row database calls and external calls inside transactions.
* Prefer feature-local React components until the same behavior is needed in multiple places. Reuse the session provider, API interceptor, error formatter, dialog controls and role policy. Preserve keyboard focus, accessible names for icon buttons, loading, empty, denied and retry states. Test narrow and wide screens. Do not add a second token store or duplicate role checks as authorization.
* Use exact paise for INR amounts and explicit units for energy. Preserve UTC timestamps and reporting time zone boundaries. Distinguish missing values from zero. Log only safe metadata. Return a stable error code and request ID. Show a recoverable action to the user. Never expose traces or raw provider errors.
* In shared utilities prefer pure functions with explicit inputs. Add tests for invalid inputs and boundary cases. For external effects use a unique command reference and document how a timeout is reconciled.

## Pull request checklist

- [ ] Identify the section, affected owners, existing route and behavioral change. Base the change on the reviewed predecessor.
- [ ] Update the contract register for changed operations, collection ownership, roles or file permissions. Describe rollback for stateful changes.
- [ ] Add local unit tests and an integration test for each changed boundary. Include denial, duplicate or stale requests as appropriate.
- [ ] Run the [baseline checks](README.md#how-to-reproduce). Review every generated diff. Include only intended files.
- [ ] For runtime changes run the relevant existing suite. For Java use Maven verify and applicable smoke or parity scripts in [the Java guide](../../backend-java/README.md). For React run the production build and workspace browser suite. Use disposable test data and stub providers.
- [ ] Record results and unverified cases. Keep merge, rollout and production verification separate.

## What automation enforces

The architecture job checks the named reactor and dependencies, package boundaries, loopback defaults and unique ports, collection mapping and GridFS pairs, legacy endpoint uniqueness, typed read targets, strict type checking and the two inventories. The tests also mutate temporary copies to confirm failures. The frontend graph follows static imports, re-exports and literal lazy imports starting at the app entry. It excludes styles, test entry points, CommonJS requires and type-only entry points.

Manual review remains necessary for data classification, permission semantics, response parity, query performance, runtime overrides and correctness of external effects. If a new router style, package convention or import pattern is intentional, extend the scanner and its fixtures in the same review.
