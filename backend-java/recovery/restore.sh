#!/usr/bin/env bash
# Check a backup and restore it next to the existing data, never over it. See README.md.
#   restore.sh FILE            restores database x as <prefix>x
#   CW_RESTORE_PREFIX          default drill_
#   CW_RESTORE_CONFIG, CW_RESTORE_PORT   like CW_BACKUP_CONFIG and CW_BACKUP_PORT, for the server that receives the data
set -euo pipefail
file=${1:?Name the backup file}
prefix=${CW_RESTORE_PREFIX-drill_}
[[ $prefix =~ ^[a-z][a-z0-9_]{0,15}$ ]] || { echo 'A prefix keeps the restored data apart from the original databases' >&2; exit 2; }
target=(--host 127.0.0.1 --port "${CW_RESTORE_PORT:-27017}")
[[ -n ${CW_RESTORE_CONFIG:-} ]] && target=(--config "$CW_RESTORE_CONFIG")
(cd "$(dirname "$file")" && sha256sum --check --quiet "$(basename "$file").sha256") || { echo 'The backup is damaged. Use another one' >&2; exit 1; }
# --stopOnError: a partly restored database must not look complete. Users and roles of the server are not touched.
${CW_MONGORESTORE:-mongorestore} "${target[@]}" --archive --gzip --stopOnError --quiet \
  --nsExclude 'admin.*' --nsExclude 'config.*' --nsFrom '$db$.$collection$' --nsTo "$prefix"'$db$.$collection$' < "$file"
echo "restored with the prefix $prefix"
