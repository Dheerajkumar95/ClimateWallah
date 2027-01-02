# Backup and restore

`backup.sh` and `restore.sh` are prepared and tested on disposable databases. They are **not installed on any server**. That needs approval of the infrastructure work.

## Backup

```sh
CW_BACKUP_DIR=/var/backups/climatewallah CW_BACKUP_CONFIG=/etc/climatewallah/mongodump.yml bash backup.sh
```

It writes one compressed archive of all databases, tests it, stores a SHA-256 next to it, then removes archives beyond the newest 14. It stops if the disk would get full or if another backup runs. The files are readable by their owner only, because they contain personal data. Files are in the database (GridFS), so no other folder belongs to the backup.

Not in the backup, on purpose: the environment file with keys and passwords. **Without the key that seals payout profiles the restored profiles cannot be opened.** Keep it in a separate safe place.

* Run it every night from a timer, and let the timer report a failure.
* Copy each archive, encrypted, to a second machine. A backup on the same disk does not survive the loss of that disk.
* The dump is not a single point in time for all collections. Run it when nobody works, or use a replica set and add `--oplog`.

## Restore

```sh
CW_RESTORE_CONFIG=/etc/climatewallah/mongorestore.yml bash restore.sh /var/backups/climatewallah/cw-….archive.gz
```

It checks the SHA-256 and restores each database under a new name with the prefix `drill_`. It never writes over existing data. After the check, start the services with the restored database names, or rename them in a planned maintenance.

Repeat the restore on a separate machine every three months. A backup that was never restored is not a backup.

## A crash of MongoDB

The Java services ask for confirmation from the journal of the majority (`Mongo.open`). In the crash drill a server **without** a replica set still lost a few of the last confirmed records when the process was killed. The same server as a replica set with **one member** lost none in 30 rounds. Run MongoDB that way before the cutover. It needs no second machine:

```yaml
replication:
  replSetName: cw
```

Then run `rs.initiate()` once. A server with passwords also needs a key file. Take a backup first.
