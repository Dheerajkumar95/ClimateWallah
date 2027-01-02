# The new system on the machine of the present site

For the owner's case: one machine with Ubuntu 24.04, 2 processors and 8 GB runs the FastAPI site, and the Java installation takes its place there. The data is kept. `deploy/docker/host/server` does the work, and each of its steps leaves the public site as it is until `server live`.

**`server live` changes the public site. It needs the owner's own yes on that day.**

## Before

A backup of the database, the settings and the Nginx file lies on another computer, and the hoster made a snapshot.

## Steps, as root

```bash
git clone https://github.com/Dheerajkumar95/ClimateWallah.git /opt/climatewallah
cd /opt/climatewallah/deploy/docker/host
./server install                              # 15 to 30 minutes, the site keeps running
./server try staging.climatewallah.com        # needs a DNS record of this name for the machine
./server live                                 # asks for the word LIVE
```

| Step | What it does |
| --- | --- |
| `install` | Adds 4 GB of swap space and Docker from the Ubuntu packages, takes the needed values from the `.env` of FastAPI into `settings.env` without showing them, and builds the images with low priority. Run it again after every new commit, also while the tried system runs |
| `try NAME` | Gets a certificate, copies the FastAPI data, compares every record, starts the new system and shows it at `https://NAME` behind a new password. It can be repeated: each run brings a fresh copy and removes the copy before it. No mail leaves it |
| `live` | Closes the site, stops FastAPI, copies and compares the data again, starts, opens the site on Java, then switches the start after a reboot and the nightly backup on. On an error before the site opens it returns to FastAPI by itself |
| `check` | Says what the public address shows and whether all parts run |

## Updates after the change

```bash
sudo /opt/climatewallah/deploy/docker/host/server update    # the newest main
sudo /opt/climatewallah/deploy/docker/host/server undo      # the version before it, records stay
```

`update` refuses when `main` lacks the version that runs, or when files were changed on the machine. It builds in `/opt/climatewallah-next` while the site keeps running, makes a backup, and then replaces the containers and pages, which pauses the site for about a minute. When the new version does not start or the public address does not answer, the former version comes back. Afterwards the images of these two versions and the last three releases of each application are kept, older ones are removed. New keys in `settings.example` must have a default, because `update` does not change `settings.env`.

`update` tells whether a version starts and answers. Whether a new function is right is checked in its pull request.

[CONTRIBUTING.md](../../CONTRIBUTING.md) has the way from a branch to the server.

## The way back

| Command | Records made on the new site |
| --- | --- |
| `./server back` | Are left behind. FastAPI continues with its own database as it was at the change |
| `./server back keep` | Come along, in a new database beside the former one. See [what does not come along](rollback.md#what-b1-does-not-carry-back) |

Both ask for the word `BACK`. FastAPI, its database, its settings and its service stay on the machine. Nothing deletes them.

## What the script changes outside of its own folder

- `/swapfile` with its line in `/etc/fstab`, and the packages `docker.io`, `docker-compose-v2` and `docker-buildx`.
- `/etc/nginx/climatewallah/` and, at `live`, the site file: its names and its certificate stay, its other lines move to `fastapi.conf` without a change. The former file is kept as `original.conf`.
- `/etc/systemd/system/climatewallah-java*`, `/var/backups/climatewallah-move`, `/var/backups/climatewallah-java`, `/var/lib/climatewallah-java`.

The first administrator is the one of the present site, with the same password. Payments stay off.

## What was tested

`deploy/docker/host/server-test.sh` builds such a machine in a container (systemd, 2 processors, 8 GB, MongoDB without a password, FastAPI from the commit that the live site runs, demonstration records) and plays everything: install, try, a newer commit, live, a reboot, an update, an update that cannot start, its undo, a change that fails in the middle, the way back with and without new records, and a second try. GitHub Actions repeats it (workflow `Same server`).

Not tested there: the certificate from Let's Encrypt (the test brings its own), the real records, mail, and the real network of the hoster.
