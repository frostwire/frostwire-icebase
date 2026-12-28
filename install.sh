#!/bin/sh
# Installs the latest Icebase: on Linux as a service (run it as root), on macOS as a program.
set -eu
base=https://github.com/frostwire/frostwire-icebase/releases/latest/download
case "$(uname -m)" in
    x86_64) arm= ;;
    aarch64|arm64) arm=1 ;;
    *) echo "Icebase needs a 64-bit Intel, AMD or ARM processor." >&2; exit 1 ;;
esac
system=$(uname -s)
case "$system" in
    Linux) file=icebase-linux-${arm:+aarch64} ;;
    Darwin) file=icebase-macos-${arm:+arm64} ;;
    *) echo "For Windows, download Icebase from https://www.frostwire.com/downloads#icebase" >&2; exit 1 ;;
esac
file=$file$([ -n "$arm" ] || echo x86_64).tar.gz
umask 077
work=$(mktemp -d /tmp/icebase.XXXXXXXX)
trap 'rm -rf "$work"' 0
cd "$work"
curl -fsSL "$base/$file" -o "$file"
curl -fsSL "$base/SHA256SUMS.txt" -o sums
awk -v file="$file" '$2 == file' sums > sum
[ -s sum ] || { echo "SHA256SUMS.txt doesn't name $file" >&2; exit 1; }
if [ "$system" = Darwin ]; then shasum -a 256 -c sum; else sha256sum -c sum; fi
tar -xzf "$file"
if [ "$system" = Darwin ]; then
    bin=$HOME/.local/bin
    (umask 022; mkdir -p "$bin")
    mv icebase "$bin/icebase.new"
    chmod 755 "$bin/icebase.new"
    mv "$bin/icebase.new" "$bin/icebase"
    echo "Icebase is in $bin. Start it with: $bin/icebase run"
    exit
fi
chmod 700 icebase
# Setup installs its own executable in the same transaction as the service.
# Piped into sh, standard input is this script. The questions need the keyboard.
if [ ! -t 0 ] && (: </dev/tty) 2>/dev/null; then
    ./icebase setup "$@" </dev/tty
else
    ./icebase setup "$@"
fi
