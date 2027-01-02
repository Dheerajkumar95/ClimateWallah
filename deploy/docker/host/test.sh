#!/usr/bin/env bash
# Checks the web server files of this folder with a real Nginx in a container. It changes nothing on this machine.
#   test.sh [PORT]   port on which the containers of "cw start" answer. Without it only the two other states are requested
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
name=cw-front-$$
trap 'docker rm -f "$name" > /dev/null 2>&1 || true; rm -rf "$work"' EXIT
mkdir "$work/climatewallah"
cp "$here"/*.conf "$work/climatewallah/"
mv "$work/climatewallah/staging.example.conf" "$work/staging.conf"
[[ -n ${1:-} ]] && sed -i "s/127[.]0[.]0[.]1:8088/127.0.0.1:$1/" "$work/climatewallah/java.conf"
echo 'owner:{PLAIN}test' > "$work/climatewallah/staging.htpasswd"
echo 'server { listen 127.0.0.1:8099; server_name _; include /etc/nginx/climatewallah/active.conf; }' > "$work/live.conf"
ln -s maintenance.conf "$work/climatewallah/active.conf"
sed -i 's/listen 80;/listen 127.0.0.1:8098;/; /listen \[::\]:80;/d' "$work/staging.conf"
chmod -R a+rX "$work"
docker run -d --name "$name" --network host -v "$work/climatewallah:/etc/nginx/climatewallah" -v "$work/live.conf:/etc/nginx/conf.d/default.conf:ro" \
  -v "$work/staging.conf:/etc/nginx/conf.d/staging.conf:ro" nginx:1.28-alpine > /dev/null
sleep 1
export CW_NGINX_DIR=$work/climatewallah CW_NGINX="docker exec $name nginx"
bad=0
expect() { local got; got=$(curl -s -o /dev/null -m 10 -w '%{http_code}' "${@:2}" || true); [[ $got == "$1" ]] && echo "ok    $got ${*:2}" || { echo "WRONG $got ${*:2}, expected $1"; bad=1; }; }
settle() { sleep 1; }
expect 503 http://127.0.0.1:8099/
expect 503 http://127.0.0.1:8099/api/health
for state in fastapi java maintenance java; do "$here/switch" "$state" 2> /dev/null; done
settle
if [[ -n ${1:-} ]]; then
  expect 200 http://127.0.0.1:8099/
  expect 200 http://127.0.0.1:8099/api/health
  expect 401 http://127.0.0.1:8098/
  expect 200 -u owner:test http://127.0.0.1:8098/api/health
fi
# A broken file is refused and the running state stays.
echo 'broken' >> "$work/climatewallah/fastapi.conf"
if "$here/switch" fastapi 2> /dev/null; then echo 'WRONG a broken file was accepted'; bad=1; else echo 'ok    a broken file is refused'; fi
[[ $(readlink "$work/climatewallah/active.conf") == java.conf ]] || { echo 'WRONG the state changed'; bad=1; }
exit $bad
