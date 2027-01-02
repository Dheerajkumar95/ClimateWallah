# Go-live on Java: containers, test server, data move

Nothing in this folder has been installed on a server. Merging, installing and the change of the live site each need the owner's approval.

| Document | Content |
| --- | --- |
| This file | What runs, how to set up a test server, daily operation, limits |
| [cutover.md](cutover.md) | The change of the live site, step by step |
| [rollback.md](rollback.md) | The way back, before and after the site opens |
| [same-server.md](same-server.md) | The new system on the machine of the present site, with one command per step |
| [rehearsal.md](rehearsal.md) | What was proven with invented records, and what was not |

## What runs

`deploy/docker/compose.yml` describes one installation on one machine. `deploy/docker/cw` operates it.

| Container | Work | Port inside |
| --- | --- | --- |
| `pod` | Holds the common network | |
| `mongo` | MongoDB 8 as a replica set with one member, with accounts | 27017 |
| `identity`, `public`, `certification`, `energy`, `payments`, `insights` | The Java services | 18081, 18082, 18083, 18084, 18086, 18089 |
| `ai` | The Python AI engine, private | 18912 |
| `web` | Serves the pages of the site, the portal and the administration, and routes each request of the API to its service | 8080 |
| `migration` | Started only for a data step | |
| `prometheus`, `alertmanager` | Only with `CW_MONITORING=yes` | 9090, 9093 |

- The services trust requests from the same machine only. All containers therefore share one private network, and only the web port leaves it, to `127.0.0.1` of the machine. The Nginx of the machine keeps the certificate and the public address.
- The containers run without root rights and with a read-only disk. Passwords are in `settings.env`, which Git ignores.
- `routes.conf` is generated from the endpoint inventory with `python3 deploy/docker/routes.py --write`. GitHub Actions compares it.
- Not part of the installation: the Spring gateway, the job worker, Redis, RabbitMQ and the services for documents, earnings and collaboration. They were needed for the comparison of calculations only. No page uses them.
- The site, the portal and the administration are [separate applications](../frontend/microfrontends.md) on one address. Their releases lie in `CW_FRONTENDS_DIR`, outside the images. A release or a rollback of one of them takes effect at once and restarts nothing.
- A release of the data has a name (`CW_RUN`). The services open `cw_<area>_release_<name>` and refuse every other release, so a test cannot open live data by mistake.

## Set up a test server

Needs: a separate machine with 8 GB of memory, 2 processors, 40 GB of free disk, Docker Engine 25 or later with Compose 2.24 or later, Git, Nginx, `curl` and `openssl`, and an address such as `staging.…` of its own. Do not use the live machine: the build alone can take its memory.

```bash
git clone <repository> /opt/climatewallah && cd /opt/climatewallah/deploy/docker
./cw init                 # creates settings.env with random secrets
nano settings.env         # CW_RUN, CW_SITE_URL, and the values from the FastAPI settings named there
./cw build                # services and the three applications, 10 to 20 minutes the first time
./cw database
./cw load /path/to/climatewallah-….archive.gz      # with its .sha256 file beside it
./cw review               # read it. Sums of money and open problems are in it
./cw import
./cw prove
./cw release all          # site, portal and admin of this commit
./cw start
./cw smoke                # says which release each address shows
```

Settings with a path (`CW_FRONTENDS_DIR`, `CW_BACKUP_DIR`) need a folder that the person who runs `cw` can write to. Run `cw` as root, or change them.

To look at an empty installation first, leave out `load`, `review`, `import` and `prove` and use `CW_START_EMPTY=yes ./cw start`.

Then the web server of the test machine:

1. Copy `deploy/docker/host/*.conf` to `/etc/nginx/climatewallah/`, and the content of `staging.example.conf` to a site of its own with the real name.
2. Create the password file with `htpasswd -c /etc/nginx/climatewallah/staging.htpasswd owner`.
3. Add the certificate, for example with `certbot --nginx`. Run `nginx -t` and reload.

A test server with a copy of the real records holds personal data. Keep the password in front of it, leave `CW_MAIL_AUDIENCE=listed` so that only the addresses in `CW_MAIL_LIST` get mail, and delete the installation after the tests (`docker compose -p climatewallah-<CW_RUN> down -v`, then the loaded backup file).

Start after a reboot and nightly backup: adjust the path in `deploy/docker/host/climatewallah-java*.service`, copy the three unit files to `/etc/systemd/system`, then `systemctl enable climatewallah-java.service` and `systemctl enable --now climatewallah-java-backup.timer`.

## Daily operation

| Task | Command |
| --- | --- |
| State, log, quick check | `cw status`, `cw logs energy`, `cw smoke` |
| Backup now | `cw backup` |
| New version of everything | `git fetch`, check out the approved commit, `cw build`, `cw backup`, `cw start`, then `cw release all` |
| New version of one application | Check out the approved commit, `cw build apps`, `cw release portal` (or `site`, `admin`) |
| One application back to its release before | `cw rollback portal` |
| Which releases are live and kept, remove old ones | `cw releases`, `cw releases portal 5` keeps the newest five |
| Everything back to the former version | `cw rollback` for each of the three applications, check out the former commit, `cw start`. Its images are still there, so no build is needed |
| Stop, with all data kept | `cw stop` |

`CW_VERSION` is the commit. `cw` uses the images of the commit that is checked out.

Order matters: the services first and the pages after them, and the other way round on the way back. After `cw build apps` alone, the running services stay those of the former commit. So release one application alone only when its pages need nothing new from the API, and check out the commit of the services again before the next `cw start`.

`cw release` opens the sign-in page (or the home page) of the new release through the web container and returns to the release before when that fails. Open one signed-in page by hand as well.

To restore a backup of this installation, follow [recovery/README.md](../../backend-java/recovery/README.md#restore). Inside the container the command is `docker compose … exec -T mongo bash /cw/mongo.sh restore --archive --gzip < file`. Restore to an empty installation, never over a running one.

## Values that wait for the owner

Each has a safe default, so none of them stops the preparation.

| Decision | Setting | Until then |
| --- | --- | --- |
| Who receives alerts | `CW_MONITORING=yes` and `CW_ALERTS_FILE` | No alerts are sent |
| Second place for backups | `CW_BACKUP_COPY`, a program that gets the file name | `cw backup` prints a warning each time |
| How long backups stay | `CW_BACKUP_KEEP` | The newest 14 |
| Size of the server | `CW_HEAP`, `CW_SERVICE_MEMORY`, `CW_MONGO_MEMORY`, `CW_MONGO_CACHE_GB` | Values for 8 GB |
| Codes by SMS | `CW_SMS_LIST` on a test server. The key and the switch are in the application, for the Super Admin | SMS stays off |
| How long audit records stay | `ARCHIVE` in `backend-java/mongo-migration` | Everything stays |
| Real payments | None, on purpose. The services refuse live keys | Everything runs without payment |

## What changes for people

- Everybody signs in once more. Passwords stay the same.
- Editing of uploaded PDFs and photos becomes visible, and reviewers and auditors get the verification form (KYC) and the role change. FastAPI has none of them. `CW_FILE_EDITING=false` and `CW_PROFESSIONAL_KYC=false` in `settings.env` hide them in the next `cw build apps`. The same commit then has two releases, and `cw release` asks for the name.
- Reviewers and auditors who were approved before keep working. They have no verification record after the move, because FastAPI never had one.
- The saved Gemini key moves only when `AI_CONFIG_ENCRYPTION_SECRET` has the old value (or the old `JWT_SECRET`, when the first was not set). Otherwise an administrator enters the key again.
- Saved payment gateway keys do not move, and paid mode is off after the import.

## Private documents

Verification photos, PAN copies and bank details are in the same database as all other records. Everybody who can read a backup file can read the photos. Bank details and PAN are sealed with `CW_PAY_KEY`, so a backup without `settings.env` cannot open them, and losing that key loses them.

- Keep `settings.env` and the backups in different places.
- The second place for backups should encrypt them. `CW_BACKUP_COPY` names the program that does it.
- Delete the backups of a test server together with the test server.

## Limits

- One machine. When it fails, the site is down until a backup runs on another machine. Records since the last backup are then lost.
- An update of the services restarts them. The API answers "not available" for about a minute. An update of the pages alone interrupts nothing.
- The web server of the machine must pass the address of the visitor itself (`host/java.conf`). Behind a further proxy or CDN, its real-address settings have to be added first. Otherwise the limits for sign-in count all visitors as one.
