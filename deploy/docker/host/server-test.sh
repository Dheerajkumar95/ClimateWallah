#!/usr/bin/env bash
# Plays "server" on a copy of the present machine: Ubuntu 24.04 with systemd, 2 processors, 8 GB, the FastAPI site of an earlier commit,
# MongoDB without a password and Nginx with a certificate. Everything lives in one disposable container with its own Docker inside.
#   server-test.sh [STEP ...]     all steps, or only the named ones on a machine that --keep left behind
# It needs the full history of the repository. CW_TEST_PROXY and CW_TEST_CA are for a network with its own proxy.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); repo=$(git -C "$here" rev-parse --show-toplevel)
box=cw-server-test old=62d02a2
steps=(machine site install try update live reboot release broken keep again)
keep=no; [[ ${1:-} == --keep ]] && { keep=yes; shift; }
(( $# )) && steps=("$@")
on() { docker exec -i ${CW_TEST_PROXY:+-e HTTPS_PROXY=$CW_TEST_PROXY -e CW_BUILD_NETWORK=host -e CW_BUILD_CA=/usr/local/share/ca-certificates/test-proxy.crt -e CW_BUILD_TRUST=/root/trust.jks -e CW_BUILD_MAVEN=/root/maven.xml -e NO_PROXY=127.0.0.1,localhost,.test} -e CW_NO_SWAP=yes -e CW_TRY_CERT=/etc/letsencrypt/live/climatewallah.test "$box" bash -euo pipefail -c "$1"; }
server=/opt/climatewallah/deploy/docker/host/server
done_() { printf '\n######## %s (%s s)\n' "$1" "$SECONDS"; }
expect() { if on "$2" > /tmp/cw-expect.log 2>&1; then echo "ok    $1"; else echo "WRONG $1"; tail -n 30 /tmp/cw-expect.log; exit 1; fi; }
finish() { [[ $keep == yes ]] || docker rm -fv "$box" > /dev/null 2>&1 || true; }
trap finish EXIT
trap 'echo "STOPPED in line $LINENO"' ERR
shows_fastapi='curl -fsS https://climatewallah.test/ | grep -q "the former page" && curl -fsS https://climatewallah.test/api/health'
shows_java='curl -fsS https://climatewallah.test/ | grep -q /_apps/site/ && curl -fsS https://climatewallah.test/api/health && curl -fsS https://climatewallah.test/api/public/home'
login='curl -fsS -H "Content-Type: application/json" -H "Origin: https://$NAME" $AUTH -d "{\"identifier\":\"admin\",\"password\":\"Test-Admin-2027\"}" https://$NAME/api/admin/auth/login'
ask='curl -fsS -H "Content-Type: application/json" -H "Origin: https://climatewallah.test" -d "{\"name\":\"Visitor\",\"email\":\"$WHO@example.com\",\"phone\":\"1234567890\",\"message\":\"A question\"}" https://climatewallah.test/api/public/enquiries'

for step in "${steps[@]}"; do case $step in
  machine)
    docker rm -fv "$box" > /dev/null 2>&1 || true
    docker build -q --network host ${CW_TEST_PROXY:+--build-arg HTTPS_PROXY} -t cw-server-test - > /dev/null <<'D'
FROM mongo:8.0 AS mongo
FROM ubuntu:24.04
RUN apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends systemd systemd-sysv dbus nginx curl git python3-venv openssl ca-certificates iproute2 gawk kmod iptables libcurl4t64 > /dev/null
COPY --from=mongo /usr/bin/mongod /usr/bin/mongosh /usr/bin/mongodump /usr/bin/mongorestore /usr/bin/
RUN systemctl mask systemd-udevd.service systemd-logind.service systemd-networkd-wait-online.service systemd-binfmt.service systemd-modules-load.service getty.target console-getty.service dev-hugepages.mount sys-fs-fuse-connections.mount systemd-resolved.service
STOPSIGNAL SIGRTMIN+3
CMD ["/lib/systemd/systemd"]
D
    docker run -d --name "$box" --hostname server --privileged --cgroupns private --cpuset-cpus 0,1 --memory 8g --memory-swap 8g --tmpfs /run --tmpfs /run/lock -v /var/lib/docker -v /var/lib/containerd \
      --add-host climatewallah.test:127.0.0.1 --add-host www.climatewallah.test:127.0.0.1 --add-host staging.climatewallah.test:127.0.0.1 cw-server-test > /dev/null
    for _ in $(seq 30); do on 'systemctl is-system-running | grep -qE "running|degraded"' && break || sleep 1; done
    if [[ -n ${CW_TEST_PROXY:-} ]]; then
      docker cp -q "$CW_TEST_CA" "$box":/usr/local/share/ca-certificates/test-proxy.crt
      docker cp -q -L /etc/ssl/certs/java/cacerts "$box":/root/trust.jks
      hostport=${CW_TEST_PROXY#http://}
      on "update-ca-certificates > /dev/null 2>&1; mkdir -p /etc/systemd/system/docker.service.d; printf '[Service]\nEnvironment=HTTPS_PROXY=$CW_TEST_PROXY NO_PROXY=127.0.0.1,localhost,.test\n' > /etc/systemd/system/docker.service.d/proxy.conf
          echo '<settings><proxies><proxy><id>p</id><active>true</active><protocol>https</protocol><host>${hostport%:*}</host><port>${hostport#*:}</port></proxy></proxies><mirrors><mirror><id>m</id><mirrorOf>central</mirrorOf><url>https://maven-central.storage-download.googleapis.com/maven2</url></mirror></mirrors></settings>' > /root/maven.xml"
    fi
    on 'mkdir -p /opt/climatewallah'
    (cd "$repo" && { git ls-files -z --cached --others --exclude-standard; printf '.git\0'; } | tar -c --null -T - --ignore-failed-read 2> /dev/null) | docker exec -i "$box" tar -x -C /opt/climatewallah --no-same-owner
    done_ 'an empty Ubuntu 24.04' ;;
  site)
    on "git config --global --add safe.directory '*'; mkdir -p /var/www/climatewallah && cd /opt/climatewallah && git archive $old backend deploy | tar -x -C /var/www/climatewallah
      cd /var/www/climatewallah/backend && python3 -m venv venv && venv/bin/pip install -q ${CW_TEST_PROXY:+--cert /etc/ssl/certs/ca-certificates.crt} -r requirements.txt 2>&1 | tail -n 3
      id climatewallah > /dev/null 2>&1 || useradd --system --home /var/www/climatewallah climatewallah; id mongodb > /dev/null 2>&1 || useradd --system mongodb; mkdir -p /var/lib/mongodb; chown mongodb /var/lib/mongodb"
    on 'cd /var/www/climatewallah
      key=$(backend/venv/bin/python -c "from cryptography.fernet import Fernet; print(Fernet.generate_key().decode())")
      cat > backend/.env <<END
FRONTEND_URL=https://climatewallah.test
CORS_ORIGINS=https://climatewallah.test
COOKIE_SECURE=auto
MONGO_URL="mongodb://127.0.0.1:27017"
DB_NAME=earth_db
JWT_SECRET=$(openssl rand -hex 48)
ADMIN_LOGIN_ID=admin
ADMIN_EMAIL=admin@example.com
ADMIN_INITIAL_PASSWORD=Test-Admin-2027
EMAIL_ENABLED=false
SMTP_HOST=mail.example.com
SMTP_PASSWORD="with \$dollar #and space"
DATA_ENCRYPTION_KEY=$key
RAZORPAY_KEY_ID=
END
      chmod 600 backend/.env; chown -R climatewallah:climatewallah backend/.env
      mkdir -p frontend/build/static; echo "the former page" > frontend/build/index.html; echo "x" > frontend/build/static/a.js
      cp deploy/climatewallah.service /etc/systemd/system/
      printf "[Unit]\nDescription=MongoDB\n[Service]\nUser=mongodb\nExecStart=/usr/bin/mongod --dbpath /var/lib/mongodb --bind_ip 127.0.0.1\n[Install]\nWantedBy=multi-user.target\n" > /etc/systemd/system/mongod.service
      d=/etc/letsencrypt/live/climatewallah.test; mkdir -p $d; echo "ssl_protocols TLSv1.2 TLSv1.3;" > /etc/letsencrypt/options-ssl-nginx.conf
      openssl req -x509 -newkey rsa:2048 -nodes -days 9 -subj /CN=climatewallah.test -addext "subjectAltName=DNS:climatewallah.test,DNS:*.climatewallah.test" -keyout $d/privkey.pem -out $d/fullchain.pem 2> /dev/null
      cp $d/fullchain.pem /usr/local/share/ca-certificates/site.crt; update-ca-certificates > /dev/null 2>&1
      rm -f /etc/nginx/sites-enabled/default; systemctl daemon-reload; systemctl enable -q --now mongod'
    docker cp -q "$here/server-test.nginx" "$box":/etc/nginx/sites-enabled/climatewallah
    on '[[ -e /proc/net/if_inet6 ]] || sed -i "/listen \[::\]/d" /etc/nginx/sites-enabled/climatewallah; nginx -t 2> /dev/null; systemctl enable -q nginx climatewallah; systemctl restart nginx climatewallah; for i in $(seq 40); do curl -fsS http://127.0.0.1:8000/api/health > /dev/null 2>&1 && break; sleep 1; done
      cd /var/www/climatewallah/backend; set -a; . <(grep -vE "SMTP_PASSWORD" .env); CW_DEMO_SEED_ENABLED=true CW_DEMO_CLIENT_PASSWORD=Test-Demo-2027 CW_DEMO_AUDITOR_PASSWORD=Test-Demo-2027 CW_DEMO_REVIEWER_PASSWORD=Test-Demo-2027 venv/bin/python demo_seed.py seed --apply 2>&1 | tail -n 3 || true'
    expect 'the former site runs' "$shows_fastapi"
    expect 'its administrator signs in' "NAME=climatewallah.test AUTH=; $login"
    done_ 'the FastAPI site' ;;
  install)
    on "$server install"
    expect 'the public site is unchanged' "$shows_fastapi"
    done_ 'installed' ;;
  try)
    on "$server try staging.climatewallah.test" | tee /tmp/cw-try.log
    auth="-u owner:$(sed -n 's/^Password: //p' /tmp/cw-try.log)"
    sed -i '/^Password/d' /tmp/cw-try.log
    expect 'the administrator signs in to the copy' "NAME=staging.climatewallah.test AUTH='$auth'; $login"
    expect 'the public site is unchanged' "$shows_fastapi"
    expect 'the check agrees' "$server check"
    on 'free -m | head -2; docker stats --no-stream --format "{{.Name}} {{.MemUsage}}"'
    done_ 'tried' ;;
  update)
    # A newer commit arrives while the tried system runs on its port.
    on "git -C /opt/climatewallah -c user.name=Test -c user.email=test@example.com commit -q --allow-empty -m 'A newer commit'; $server install | tail -n 3"
    expect 'the tried system still runs' 'curl -fsS http://127.0.0.1:8088/api/health'
    expect 'the public site is unchanged' "$shows_fastapi"
    done_ 'updated' ;;
  live)
    expect 'nothing happens without the word' "! (echo no | $server live) && $shows_fastapi"
    on "echo LIVE | $server live"
    expect 'the public site is Java' "$shows_java"
    expect 'its administrator signs in' "NAME=climatewallah.test AUTH=; $login"
    expect 'a visitor asks' "WHO=after; $ask"
    done_ 'live' ;;
  reboot)
    # First in order, then as in a power cut.
    for way in restart cut; do
      on 'journalctl -q -u climatewallah-java.service --no-pager | wc -l > /root/lines'
      if [[ $way == restart ]]; then docker restart -t 90 "$box" > /dev/null; else docker kill "$box" > /dev/null; docker start "$box" > /dev/null; fi
      # Asked from outside. With cgroup v2 a process of "docker exec" in the root group of the machine stops systemd from
      # handing out the memory controller while it starts, and then no container with a memory limit can run.
      address=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$box")
      for _ in $(seq 60); do curl -fsk -m 5 -o /dev/null --noproxy climatewallah.test --resolve "climatewallah.test:443:$address" https://climatewallah.test/api/health && break; sleep 4; done
      on 'for i in $(seq 30); do systemctl is-active -q climatewallah-java.service && break; sleep 2; done; systemctl --no-pager status climatewallah-java.service | head -5 || true
          journalctl -q -u climatewallah-java.service --no-pager | tail -n "+$(($(cat /root/lines) + 1))" | grep -iE "error|fail|exited|did not" || true'
      expect "the Java site comes back after a reboot ($way)" "$shows_java"
      expect 'FastAPI stays off' '! systemctl is-active climatewallah.service'
    done
    expect 'the nightly backup runs as a service' 'systemctl start climatewallah-java-backup.service'
    expect 'the check agrees' "$server check"
    done_ 'rebooted' ;;
  release)
    # The daily work after the change: a newer version, one that cannot start, and the way back from a good one.
    commit='git -C /opt/climatewallah -c user.name=Test -c user.email=test@example.com'
    runs='docker ps --format "{{.Image}}" | grep -qx "climatewallah/java:$(cat /root/expected)"'
    on "git -C /opt/climatewallah rev-parse --short=12 HEAD > /root/first
        $commit checkout -q -b team; $commit commit -q --allow-empty -m 'Work of the team'; git -C /opt/climatewallah rev-parse --short=12 HEAD > /root/second
        printf '\nENTRYPOINT [\"false\"]\n' >> /opt/climatewallah/deploy/docker/ai.Dockerfile; $commit commit -q -a -m 'A mistake'; git -C /opt/climatewallah rev-parse --short=12 HEAD > /root/third
        git -C /opt/climatewallah checkout -q --detach \$(cat /root/first)"
    expect 'an installation is refused while Java is live' "! $server install"
    expect 'main without the running version is refused' "$server update > /root/refused 2>&1 || true; grep -q 'main does not contain' /root/refused && $shows_java"
    on "$server update \$(cat /root/second)"
    expect 'the newer version runs' "cp /root/second /root/expected; $runs && $shows_java"
    expect 'the records are still there' "NAME=climatewallah.test AUTH=; $login"
    expect 'a version that does not start is taken back' "! $server update \$(cat /root/third) && $runs && $shows_java && [[ \$(git -C /opt/climatewallah rev-parse --short=12 HEAD) == \$(cat /root/second) ]]"
    expect 'the check agrees' "$server check"
    expect 'undo brings the first version' "echo UNDO | $server undo; cp /root/first /root/expected; $runs && $shows_java"
    expect 'nothing is left of the build' '[[ ! -e /opt/climatewallah-next && -z $(git -C /opt/climatewallah status --porcelain --untracked-files=no) ]]'
    done_ 'updated the live site' ;;
  keep)
    on "echo BACK | $server back keep"
    expect 'the public site is FastAPI' "$shows_fastapi"
    expect 'the question of the visitor came along' 'mongosh --quiet "mongodb://127.0.0.1/$(sed -n s/^DB_NAME=//p /var/www/climatewallah/backend/.env)" --eval "quit(db.enquiries.countDocuments({email: \"after@example.com\"}) == 1 ? 0 : 1)"'
    expect 'its administrator signs in' "NAME=climatewallah.test AUTH=; $login"
    expect 'the check agrees' "$server check"
    done_ 'back with the new records' ;;
  broken)
    # Back without the new records, then a change that fails in the middle.
    on "echo BACK | $server back"
    expect 'the public site is FastAPI' "$shows_fastapi"
    on 'cd /opt/climatewallah; v=$(git rev-parse --short=12 HEAD); docker tag climatewallah/ai:$v kept; docker tag busybox:1.37 climatewallah/ai:$v'
    expect 'a failed change returns to FastAPI by itself' "! (echo LIVE | $server live) && $shows_fastapi && systemctl is-active climatewallah.service"
    on 'cd /opt/climatewallah; docker tag kept climatewallah/ai:$(git rev-parse --short=12 HEAD)'
    on "echo LIVE | $server live | tail -n 4"
    expect 'the next attempt works' "$shows_java"
    expect 'a visitor asks' "WHO=after; $ask"
    done_ 'a failed change' ;;
  again)
    on "$server try staging.climatewallah.test | grep -v ^Password | tail -n 4"
    expect 'the public site is unchanged' "$shows_fastapi"
    done_ 'tried once more' ;;
  *) echo "Unknown step $step" >&2; exit 2 ;;
esac; done
