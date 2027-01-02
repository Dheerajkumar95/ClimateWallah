#!/usr/bin/env bash
# Release and roll back one frontend application without touching the others or the backend.
#
#   frontends.sh install <build folder>        copy the releases of `npm run build:apps`. Nothing goes live
#   frontends.sh activate <app> <release>      make a release live
#   frontends.sh rollback <app>                make the release before it live again
#   frontends.sh status
#   frontends.sh prune <app> <number>          keep the newest releases, and always the live one and the one before it
#
# CW_FRONTENDS_DIR  folder that deploy/nginx-frontends.conf serves (required)
# CW_PUBLIC_URL     if set, activate and rollback open the application there and switch back when it does not answer
#
# A release is a folder that never changes. Only the link `current` moves, in one step.
set -euo pipefail
umask 022
fail() { echo "$*" >&2; exit 1; }

: "${CW_FRONTENDS_DIR:?Set CW_FRONTENDS_DIR to the folder that Nginx serves.}"
[[ "$CW_FRONTENDS_DIR" == /?* ]] || fail 'CW_FRONTENDS_DIR must be an absolute path.'
apps="$CW_FRONTENDS_DIR/_apps"
mkdir -p "$apps"
exec 9>"$CW_FRONTENDS_DIR/.lock"
flock -n 9 || fail 'Another frontend release is running.'

known() { [[ "$1" =~ ^(site|portal|admin)$ ]] || fail "Unknown application '$1'. Choose site, portal or admin."; }
named() { [[ "$1" =~ ^[0-9a-f]{12}-[0-9a-f]{6}(-local)?$ ]] || fail "'$1' is not the name of a release."; }
live() { readlink "$apps/$1/$2" 2>/dev/null || true; }
point() { # link, release, application
  ln -s "$2" "$apps/$3/.$1.$$"
  mv -T "$apps/$3/.$1.$$" "$apps/$3/$1"
}
unpoint() { # link, application
  local link="$1" app="$2"
  rm -f -- "${apps:?}/${app:?}/${link:?}"
}

# A release must belong to the application and hold every file that its page names.
complete() { # folder, application, release
  python3 - "$@" <<'PY' || fail "Release $3 of $2 is incomplete."
import json, pathlib, re, sys
folder, app, release = pathlib.Path(sys.argv[1]), *sys.argv[2:]
try:
    named = json.loads((folder / 'version.json').read_text())
    page = (folder / 'index.html').read_text()
except (OSError, ValueError) as error:
    sys.exit(str(error))
prefix = f'/_apps/{app}/{release}/'
files = re.findall(r'(?:src|href)="(/[^"]+)"', page)
wrong = [file for file in files if not file.startswith(prefix) or not (folder / file[len(prefix):]).is_file()]
if (named.get('app'), named.get('release')) != (app, release) or wrong or not any(file.endswith('.js') for file in files):
    sys.exit(f'Found {named.get("app")} {named.get("release")}, missing {wrong}')
PY
}

answers() { # application, release
  [[ -n "${CW_PUBLIC_URL:-}" ]] || return 0
  local url="${CW_PUBLIC_URL%/}" path=/ page file
  [[ "$1" == site ]] || path="/$1/login"
  page="$(curl --fail --silent --show-error --max-time 15 "$url$path")" || return 1
  [[ "$page" == *"/_apps/$1/$2/"* ]] || { echo "$url$path does not show release $2." >&2; return 1; }
  for file in $(grep -oE "/_apps/$1/$2/static/[A-Za-z0-9/._-]+" <<<"$page" | sort -u); do
    curl --fail --silent --show-error --max-time 15 --output /dev/null "$url$file" || return 1
  done
}

switch() { # application, release
  local before older
  before="$(live "$1" current)" older="$(live "$1" previous)"
  [[ "$before" != "$2" ]] || { echo "$1 already shows $2."; return 0; }
  complete "$apps/$1/$2" "$1" "$2"
  [[ -z "$before" ]] || point previous "$before" "$1"
  point current "$2" "$1"
  if ! answers "$1" "$2"; then
    if [[ -n "$before" ]]; then
      point current "$before" "$1"
      if [[ -n "$older" ]]; then point previous "$older" "$1"; else unpoint previous "$1"; fi
      fail "$1 $2 did not answer. $before is live again."
    fi
    unpoint current "$1"
    fail "$1 $2 did not answer. It was the first release, so none is live now."
  fi
  printf '%s %s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "${before:-none}" "$2" >> "$apps/$1/.history"
  echo "$1 shows $2. Before: ${before:-none}."
}

command="${1:-}"; shift || true
case "$command" in
  install)
    source_dir="${1:?Name the build folder.}"
    shopt -s nullglob
    found=("$source_dir"/_apps/*/*/version.json)
    ((${#found[@]})) || fail "$source_dir holds no release."
    for file in "${found[@]}"; do
      folder="$(dirname "$file")" release="$(basename "$(dirname "$file")")" app="$(basename "$(dirname "$(dirname "$file")")")"
      known "$app"
      named "$release"
      complete "$folder" "$app" "$release"
      if [[ -e "$apps/$app/$release" ]]; then
        # Open pages still load parts of it, so an installed release is never replaced.
        diff -rq "$folder" "$apps/$app/$release" >/dev/null || fail "$app $release is installed with other content."
        echo "$app $release is already installed."
        continue
      fi
      mkdir -p "$apps/$app"
      # A copy that was interrupted keeps its own name and is never served.
      incoming="$(mktemp -d "$apps/$app/.incoming.XXXXXX")"
      cp -R "$folder/." "$incoming/"
      chmod -R u+rwX,go+rX "$incoming"
      mv -T "$incoming" "$apps/$app/$release"
      echo "$app $release installed."
    done ;;
  activate)
    known "${1:-}"
    named "${2:-}"
    switch "$1" "$2" ;;
  rollback)
    known "${1:-}"
    before="$(live "$1" previous)"
    [[ -n "$before" ]] || fail "$1 has no release to return to."
    switch "$1" "$before" ;;
  status)
    for app in site portal admin; do
      echo "$app: live $(live "$app" current | grep . || echo none), before $(live "$app" previous | grep . || echo none)"
      find "$apps/$app" -mindepth 1 -maxdepth 1 -type d ! -name '.*' -printf '  %f\n' 2>/dev/null | sort || true
    done ;;
  prune)
    app="${1:-}"
    known "$app"
    # Two older releases must stay, so that pages opened before a release can load their remaining parts.
    { [[ "${2:-}" =~ ^[0-9]{1,3}$ ]] && ((10#$2 >= 3)); } || fail 'Keep at least 3 releases.'
    find "$apps/$app" -mindepth 1 -maxdepth 1 -type d ! -name '.*' -printf '%C@ %f\n' | sort -rn | tail -n "+$((10#$2 + 1))" |
      while read -r _ release; do
        named "$release"
        [[ "$release" == "$(live "$app" current)" || "$release" == "$(live "$app" previous)" ]] && continue
        rm -rf -- "${apps:?}/${app:?}/${release:?}"
        echo "$app $release removed."
      done ;;
  *) sed -n '2,13p' "$0"; exit 1 ;;
esac
