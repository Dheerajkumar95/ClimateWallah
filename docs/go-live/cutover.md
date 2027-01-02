# Cutover: the live site changes to Java

**Do not start without the owner's written approval for this step, on this date.** The steps change the live site.

FastAPI, its database, its files and its service stay on the machine unchanged. That is the way back.

## Before the day

- [ ] The pull requests are reviewed, merged by the owner, and the commit to install is named.
- [ ] The same commit ran on the test server with a fresh copy of the real data. `cw review` was read, `cw import` and `cw prove` ended with `DONE`.
- [ ] The owner and one person per role used the test server: client, reviewer, auditor, administrator. One reviewer and one auditor went through verification with invented documents.
- [ ] The time of each step on the test server is written down. The table below then has real numbers.
- [ ] The machine has the free memory for FastAPI and Java side by side (8 GB), or Java gets a machine of its own.
- [ ] The free disk is at least six times the size of the FastAPI database: backup, snapshot, release and the images.
- [ ] `settings.env` for the live site is ready, with a new `CW_RUN` (for example `live1`), the public address, mail settings and `CW_MAIL_AUDIENCE=everyone`. A copy is in a safe place.
- [ ] `cw build`, `cw release all` and `cw database` are done. They can run while FastAPI works.
- [ ] `deploy/docker/host/fastapi.conf` has the same rules as the present site file. The locations in the HTTPS block are replaced by `include /etc/nginx/climatewallah/active.conf;` and `switch fastapi` was run. Visitors see no difference.
- [ ] The second place for backups works, and somebody receives alerts, or the owner accepts to start without.
- [ ] A quiet hour is chosen, and people were told that they have to sign in again.

## The change

| | Step | Command | Goes on only when |
| --- | --- | --- | --- |
| 1 | Close the site | `host/switch maintenance` | The public address shows the notice, `/api/health` answers 503 |
| 2 | Stop FastAPI | `systemctl stop <FastAPI service>` | `systemctl is-active` says `inactive`. Nobody can write now |
| 3 | Back up FastAPI | `backend-java/recovery/backup.sh` | It prints the file. Copy it to the second place |
| 4 | Load | `cw load FILE` | `Loaded as …` |
| 5 | Review | `cw review` | No problem that was not accepted on the test server |
| 6 | Import and compare | `cw import` | `DONE IMPORT` |
| 7 | Start | `cw start`, `cw smoke` | Every line says `ok` |
| 8 | Look, with the site still closed | Through an SSH tunnel: `ssh -L 8000:127.0.0.1:8088 <server>` and `http://localhost:8000` | Sign-in as administrator works. One project, one audit, one file and one certificate open. Change nothing |
| 9 | Decide | Owner | **Last moment without loss.** Otherwise [rollback.md](rollback.md), way A |
| 10 | Open | `host/switch java` | The public address shows the site. Repeat the look of step 8 and send one test mail |
| 11 | Back up | `cw backup` | The file is there and in the second place |
| 12 | Reboot and night | `systemctl disable <FastAPI service>`, `systemctl enable climatewallah-java.service`, `systemctl enable --now climatewallah-java-backup.timer` | `systemctl list-timers` shows the backup |

When a step does not reach its condition, stop. Do not repair records by hand in the closed hour. Go back by way A, find the reason on the test server, and choose a new date. A new attempt needs a new `CW_RUN`.

## Time

The import reads every record and file three times: to check, to copy and to compare. In the rehearsal the records were few, so its time says nothing about the live data. The test server gives the number. Plan twice that time.

## The days after

- Watch `cw status`, `cw logs` and the alerts daily in the first week.
- An error in the pages of one application needs no return to FastAPI: `cw rollback site`, `portal` or `admin`, as soon as it had a second release.
- Keep FastAPI, its database and the backup of step 3 for at least 30 days, or as long as the owner decides. Delete nothing without approval.
- Decide at the end of that time when FastAPI is removed. It is not part of this preparation.
