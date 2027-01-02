# Backend

One backend with two parts. Both run together on the server.

| Folder | What it is | Start reading |
| --- | --- | --- |
| [`java/`](java/README.md) | The main backend. Every page and every API of the site is answered here | `java/<service>/src/main/java/com/climatewallah/` |
| `python/app/energy/` | The private AI and calculation service. Only the Java energy service and the file editor call it | `python/app/energy/ai_worker.py` |

## Services in `java/`

| Folder | Work |
| --- | --- |
| `identity-service` | Sign-in, OTP, users, permissions |
| `public-service` | Website content, blog, enquiries, leads |
| `certification-service` | Projects, certification, review, project room |
| `energy-service` | Energy audits, bills, reports |
| `payments-service` | Billing, payouts, applications of professionals, KYC |
| `insights-service` | Dashboards, notifications |
| `platform-web` | Code that all services share |
| `mongo-migration` | Moves the records of the former site, checks them, and returns them |
| `contracts`, `browser`, `assurance` | Checks that run in GitHub Actions |
| `monitoring`, `recovery` | Alert rules, backup and restore |
| `gateway`, `collaboration-service`, `documents-service`, `earnings-service`, `job-worker` | Groundwork for a later split. Built and tested, not started on the server |

## The rest of `python/`

`server.py`, `portal.py`, `marketplace.py` and the files around them are the former FastAPI site. It does not run any more. The checks compare Java with it, and the AI service uses a few of its modules. New functions belong in `java/`.
