# Phase 06: security, load, recovery, monitoring and release gate

Based on PR #48. FastAPI stays the only production backend. Every check ran on disposable local services with invented records. No server, live site, provider account, payment or customer message was used, and no page of the React application changed.

## State

| Part | State |
|---|---|
| Security checks of the running Java services | Done and tested |
| Load on one processor | Measured, main bottleneck removed. Not measured on the real server |
| Outages, restarts, crash of the database, backup and restore | Tested locally. Scripts are not installed on a server |
| Metrics, health, 13 alerts | Tested up to a local receiver. No real receiver yet |
| Audit retention | Archive tool done. Periods need the owner, see [audit-retention.md](audit-retention.md) |
| API compatibility | All 382 operations compared again |
| Release gate in GitHub Actions | Done. It lists what is still open |
| Mail, AI and Razorpay with approved test accounts | **Not done.** No account was provided |

## What changed in the Java services

| Situation | Before | Now |
|---|---|---|
| Database not reachable | Requests waited up to 30 seconds, then a general error | 503 with a clear text in about 5 seconds. Work continues without a restart |
| Database accepts connections but is silent | Requests waited without a limit | 503 in less than 26 seconds |
| Large list of certification projects | All records with all details were in memory. Under load services answered 500 and 503 | Read in parts. No failed request in the same test |
| Very large request body | Read completely | Refused with 413, also if the sender hides the length |
| Many forms or refused logins from one address | No limit for the address | Limited. The limit of 5 for one account is unchanged |
| Password checks | Used every processor at busy times | Limited, others wait shortly |
| Search text with a zero character | 500 | 400 |
| Health | Process only | `readyz` checks the database, `livez` the process |
| Finding a problem | No numbers, no common ID | Metrics on a separate loopback port, one log line for each request, same request ID in all services |

Settings and defaults: [backend/java/README.md](../../backend/java/README.md#phase-06--operation-and-limits).

### The browser job that once stopped after 35 minutes

A page request that never finished stayed in the list of open requests, so every later step waited two times 25 seconds. The test tool now drops requests of a page that was left, prints a request that stays open, and stops a journey after 15 minutes with the exact place where it waits. The original cause could not be reproduced, so it is not proven.

## Load

Medium data set, everything including MongoDB on one processor, people without any pause, 256 MB heap for each service unless noted.

| People at once | Before | After | After, 160 MB heap | FastAPI |
|---|---|---|---|---|
| 5 | 4.2/s, p95 15.7 s, errors | 38.5/s, p95 0.27 s | 39.8/s, p95 0.31 s | 66.0/s, p95 0.28 s |
| 20 | 23.3/s, p95 7.2 s, errors | 58.1/s, p95 0.79 s | 62.2/s, p95 0.80 s | 68.6/s, p95 0.76 s |
| 50 | 38.7/s, p95 18.2 s, errors | 73.1/s, p95 2.69 s | 70.6/s, p95 2.75 s | 67.1/s, p95 1.85 s |
| Memory of all services | | 1.4 to 1.6 GB | 1.3 to 1.4 GB | 0.4 to 0.5 GB |

* On one processor Java is not faster than FastAPI for a few people, and it needs about 1 GB more memory. With four processors and a small data set Java answered 382 requests in a second and FastAPI 166.
* The slowest operation is the project list of the administrator. It takes 0.28 s alone (FastAPI 0.23 s) and about 11 s when 50 people without pauses share one processor.
* **A server with 4 GB and one processor is tight for MongoDB, FastAPI and the Java services together.** Plan 8 GB and two processors for the time when both run. This belongs to the infrastructure decision.

## Checks

Run on 2026-12-31 with synthetic data, locally and in GitHub Actions.

| Check | Result |
|---|---|
| Java tests with MongoDB, RabbitMQ, Redis and the Python review worker | 220 run, 0 failed, 2 skipped (they need the Razorpay test account) |
| Packaged gateway smoke test, calculator parity, architecture audit | Passed |
| Contract comparison with FastAPI, status, content and stored records | 382 operations, 6,472 requests, 0 open differences. 13 operations are compared for refusals only |
| Security checks | 25 of 25 |
| Outages, restarts and alerts | 21 of 21 |
| Backup, restore, crash of the database | 10 of 10 |
| Alert rules with promtool | 13 rules, passed |
| Load on one processor of a GitHub machine, 160 MB heap | 5, 20 and 50 people: 70, 93 and 86 requests in a second, p95 0.2, 0.5 and 2.5 s, 0 failed, 1.4 GB |
| Known weaknesses in the Java libraries, high and critical, with a fix | None |
| Browser journeys with the unchanged React application on both backends | 25 journeys, 549 steps, 0 open differences |
| Mail, AI and Razorpay with real test accounts | **Not run** |

## Decisions that need the owner

1. **Test accounts** for mail, AI and Razorpay. Put them in the environment settings, never in a chat or a file of this repository.
2. **Who receives alerts**, and by which way.
3. **MongoDB as a replica set with one member.** In the crash test a single server lost a few of the last confirmed records (15 of 42,094). With one member it lost none of about 47,000. See [recovery](../../backend/java/recovery/README.md).
4. **A second place for backups**, and who keeps the encryption key.
5. **Retention periods**, see [audit-retention.md](audit-retention.md).
6. **Updates of frontend libraries.** Reported to the owner, not changed in this phase.
7. **Server size** before the cutover.

## Limits

* Response times of the real server, its network, Nginx and TLS are not measured.
* Limits for one address count in one process. A second copy of a service has its own count.
* The recovery time is for a small data set. It grows with the uploaded files.
* The security checks are automated tests of known kinds of attack. They do not replace an independent penetration test before the cutover.
* The history of a project room is stored in the project record, which cannot grow above 16 MB. This is the same as in FastAPI.
