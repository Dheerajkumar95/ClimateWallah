# Assurance checks

Security, outage, recovery and load checks against the packaged Java services. They start their own services on loopback ports with their own disposable databases and invented records, and remove them at the end.

**Never point them at a shared server, a restored production database or the live site.** They send hostile input, kill processes and fill the machine.

## Run

```sh
mvn -f backend/java/pom.xml package -DskipTests
python3 -m pip install -r backend/python/requirements.txt
docker run -d --name assurance-mongo -p 127.0.0.1:27017:27017 mongo:8.0
CW_MONGO_CONTAINER=assurance-mongo bash backend/java/assurance/verify.sh results            # everything, about 12 minutes
CW_MONGO_CONTAINER=assurance-mongo bash backend/java/assurance/verify.sh results security   # one part
```

Run one part at a time, on a machine that does nothing else. Two runs share the ports of the monitoring. A run that was killed leaves databases `cw_*_ct*` and `drill_cw_*` behind.

| Part | Script | What it proves |
|---|---|---|
| alerts | `../monitoring/alerts_test.yml` | Every alert rule fires on the described values and stays silent otherwise |
| security | `security.py` | Sessions, roles, cookies, CSRF, injection, size limits, hostile files, signed payment events, limits per visitor |
| resilience | `resilience.py` | Lost or silent database, lost identity service, killed and restarted services, and alerts that arrive at a receiver through a real Prometheus and Alertmanager |
| recovery | `recovery.py` | All databases dropped, restored from the backup script and compared by checksum and index. A database killed while it writes |
| load | `load.py` | Speed, errors and memory with everything on one processor, compared with `limits.json` |

`load.py --sides java,fastapi` measures both backends in turn. `security.py --parts sessions,limits` and similar options run a section only.

## Release gate

`gate.py RESULTS --jobs '{"verify":"success", …}'` reads the recorded results and `gate.json`. A missing result is reported as NO RESULT, never as passed. Checks that need an account or a decision are listed as NOT DONE with what they need. With `--release` any open point refuses the release. The workflow runs it without `--release`, so a draft stays green while the manual points are still visible in the summary.

To close a manual point, do the check, record the evidence in the documentation and move the line out of `manual` in a reviewed change.

`limits.json` guards against a large step back on any machine. It is not a promise about the speed of the production server.
