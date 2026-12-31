#!/usr/bin/env bash
# Write one checked backup of all MongoDB databases. See README.md. It never changes the database.
#   CW_BACKUP_DIR     target directory, outside the web root and the repository (required)
#   CW_BACKUP_CONFIG  mongodump config file with "uri: mongodb://…", readable by its owner only. Without it: 127.0.0.1:27017 without a password
#   CW_BACKUP_KEEP    how many backups stay (default 14)
set -euo pipefail
umask 077
dir=${CW_BACKUP_DIR:?Set CW_BACKUP_DIR}
keep=${CW_BACKUP_KEEP:-14}
[[ $keep =~ ^[1-9][0-9]*$ ]] || { echo 'CW_BACKUP_KEEP must be a number above 0' >&2; exit 2; }
mkdir -p "$dir"
exec 9> "$dir/.lock"
flock -n 9 || { echo 'Another backup is running' >&2; exit 1; }

source=(--host 127.0.0.1 --port "${CW_BACKUP_PORT:-27017}")
if [[ -n ${CW_BACKUP_CONFIG:-} ]]; then
  [[ $(stat -c %a "$CW_BACKUP_CONFIG") =~ ^[46]00$ ]] || { echo 'The config file holds a password. Set its mode to 600' >&2; exit 2; }
  source=(--config "$CW_BACKUP_CONFIG")
fi

# The new backup is not larger than the last one by much. A full disk would stop MongoDB itself.
last=$(find "$dir" -maxdepth 1 -name 'cw-*.archive.gz' -printf '%f %s\n' | sort | tail -1 | cut -d' ' -f2)
free=$(( $(df -P -k "$dir" | awk 'NR==2 {print $4}') * 1024 ))
if (( free < ${last:-0} * 2 + 1073741824 )); then
  echo "Not enough free space in $dir" >&2
  exit 1
fi

name=cw-$(date -u +%Y%m%dT%H%M%SZ).archive.gz
# An unfinished file keeps the name .part, and the next successful run says so. It never counts as a backup.
part=$dir/$name.part
${CW_MONGODUMP:-mongodump} "${source[@]}" --archive --gzip --quiet > "$part"
gzip -t "$part"
sum=$(sha256sum "$part" | cut -d' ' -f1)
printf '%s  %s\n' "$sum" "$name" > "$dir/$name.sha256"
mv "$part" "$dir/$name"
sync -f "$dir"

# Only complete backups count, and only files of this script are removed.
find "$dir" -maxdepth 1 -name 'cw-*.archive.gz' -printf '%f\n' | sort -r | tail -n +$((keep + 1)) | while read -r old; do
  rm -f -- "${dir:?}/${old:?}" "${dir:?}/${old:?}.sha256"
done
find "$dir" -maxdepth 1 -name 'cw-*.part' -printf 'unfinished: %f\n' >&2
echo "$dir/$name $(stat -c %s "$dir/$name") bytes sha256 $sum"
