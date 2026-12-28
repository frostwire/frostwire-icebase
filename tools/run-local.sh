#!/bin/sh
# A local server for trying things out: its own password, heartbeat key and databases in .run/.
set -eu
cd "$(dirname "$0")/.."
umask 077
mkdir -p .run
if [ ! -s .run/env ]; then
    command -v htpasswd >/dev/null || { echo "make run needs htpasswd (Linux: package apache2-utils)" >&2; exit 1; }
    openssl rand -hex 8 > .run/password
    hash=$(htpasswd -niBC 10 admin < .run/password | cut -d: -f2 | tr -d '\n' | openssl base64 -A)
    [ -n "$hash" ] || { echo "htpasswd could not make the password hash" >&2; exit 1; }
    printf 'ICEBASE_ADMIN_PASSWORD_HASH=%s\nICEBASE_PRESENCE_HASH_KEY_B64=%s\n' \
        "$hash" "$(openssl rand -base64 32)" > .run/env.new
    mv .run/env.new .run/env
fi
set -a
. ./.run/env
ICEBASE_PORT=$1
ICEBASE_DATA_DIR=$PWD/.run
set +a
echo "Dashboard: http://127.0.0.1:$1/admin  user: admin  password: $(cat .run/password)"
if [ -f icebase.toml ]; then exec ./icebase serve --config icebase.toml; fi
exec ./icebase serve
