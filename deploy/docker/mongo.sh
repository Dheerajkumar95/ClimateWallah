#!/usr/bin/env bash
# Runs inside the database container. Passwords come from its environment and never stand in a command line of the machine.
set -euo pipefail
shell() { mongosh --quiet --norc "mongodb://127.0.0.1:27017/admin?directConnection=true" "$@"; }
case ${1:?} in
  ready)
    shell --eval 'quit(db.hello().isWritablePrimary ? 0 : 1)' ;;
  prepare)
    # Safe to repeat. It creates the replica set with one member and two accounts with narrow rights.
    shell --eval '
      const env = process.env, dbs = ["identity", "public", "cert", "energy", "docs", "pay", "views"];
      db.auth("owner", env.MONGO_INITDB_ROOT_PASSWORD);
      try { rs.status(); } catch (e) { if (e.codeName !== "NotYetInitialized") throw e;
        rs.initiate({_id: "cw", members: [{_id: 0, host: "127.0.0.1:27017"}]}); }
      for (let i = 0; i < 120 && !db.hello().isWritablePrimary; i++) sleep(250);
      const give = (user, pwd, roles) => db.getUser(user) ? db.updateUser(user, {pwd, roles}) : db.createUser({user, pwd, roles});
      give("app", env.CW_APP_PASSWORD, dbs.map(name => ({role: "readWrite", db: `cw_${name}_release_${env.CW_RUN}`})));
      give("backup", env.CW_BACKUP_PASSWORD, [{role: "backup", db: "admin"}]);
      print("database ready");' ;;
  dump)
    shift
    umask 077; printf 'password: %s\n' "$CW_BACKUP_PASSWORD" > /tmp/dump.yml
    exec mongodump --config /tmp/dump.yml --username backup --authenticationDatabase admin "$@" ;;
  restore)
    shift
    umask 077; printf 'password: %s\n' "$MONGO_INITDB_ROOT_PASSWORD" > /tmp/restore.yml
    exec mongorestore --config /tmp/restore.yml --username owner --authenticationDatabase admin "$@" ;;
  names)
    shell --eval 'db.auth("owner", process.env.MONGO_INITDB_ROOT_PASSWORD); db.adminCommand({listDatabases: 1, nameOnly: true}).databases.forEach(d => print(d.name))' ;;
  *) echo "Unknown step $1" >&2; exit 2 ;;
esac
