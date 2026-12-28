#!/bin/sh
set -eu
base=https://example.com/icebase
case "$base" in https://example.com/*)
    echo "Icebase downloads are not published yet. Use the local build in docs/INSTALL.md." >&2
    exit 1 ;;
esac
arch=$(uname -m)
case "$arch" in
    x86_64|aarch64) file=icebase-linux-$arch ;;
    *) echo "Icebase needs x86_64 or aarch64 Linux." >&2; exit 1 ;;
esac
umask 077
work=$(mktemp -d /tmp/icebase.XXXXXXXX)
trap 'rm -rf "$work"' 0
cd "$work"
curl -fsSL "$base/$file" -o icebase
curl -fsSL "$base/$file.sha256" -o checksum
digest=$(awk 'NR == 1 {print $1}' checksum)
case "$digest" in *[!0-9a-fA-F]*) exit 1 ;; esac
printf '%s  icebase\n' "$digest" | sha256sum -c -
chmod 700 icebase
# Setup installs its own executable in the same transaction as the service.
# Piped into sh, standard input is this script. The questions need the keyboard.
if [ ! -t 0 ] && (: </dev/tty) 2>/dev/null; then
    ./icebase setup "$@" </dev/tty
else
    ./icebase setup "$@"
fi
