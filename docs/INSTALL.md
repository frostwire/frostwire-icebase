# Install Icebase

To try it, or to use it on macOS or Windows, see [Run it from a folder](#run-it-from-a-folder).
The rest of this page is about a server that keeps running.

Use a Linux server running systemd on x86_64 or aarch64. Run the commands
below in a private root shell. You need useradd, userdel, chown and systemctl.
Only install nginx if you want a public site. Start with local access if
you do not have a domain yet.

## One command

```sh
curl -fsSL https://github.com/frostwire/frostwire-icebase/releases/latest/download/install.sh | sh
```

Expect a checksum confirmation, then questions about applications, the
address and the password. Press Enter for the defaults. Check the summary. Type `yes` to install.
Any other answer except `y` cancels. Save the generated dashboard password
and MCP token in a password manager. You see each only once.

To accept every default without questions, for example from a script, run

```sh
curl -fsSL https://github.com/frostwire/frostwire-icebase/releases/latest/download/install.sh | sh -s -- --yes
```

Setup prints the new credentials on standard output. Keep it out of logs,
shell traces and shared terminals.

## Download and check by hand

Use a private empty directory. These steps require curl and sha256sum.
Check the release location yourself. A checksum from the same site detects
a damaged download but cannot authenticate the publisher independently.

```sh
base=https://github.com/frostwire/frostwire-icebase/releases/latest/download
file=icebase-linux-$(uname -m).tar.gz
curl -fsSLO "$base/$file"
curl -fsSLO "$base/SHA256SUMS.txt"
```

Expect the archive and `SHA256SUMS.txt`. Stop on any error.

```sh
sha256sum --ignore-missing -c SHA256SUMS.txt
```

Continue only if you see `OK` after the name of the archive.

```sh
tar -xzf "$file"
./icebase setup --dry-run
```

You should see a plan. No files, accounts or services change.

```sh
./icebase setup --yes
```

You should see the dashboard address and the new credentials. Use
`./icebase setup` without flags for the questions. A typed password takes
12 to 72 bytes. There is no password option on the command line.

## Run it from a folder

`icebase run` needs no root, no systemd and no settings. It works on Linux, on macOS 15 and later,
and on 64-bit Windows 10 and later.

```sh
icebase run
```

The first start makes the folder `icebase-data` in the current one, and prints the dashboard password
and the MCP token. You see each only once. The next start uses the same folder and keeps your reports.
Name another one with `icebase run FOLDER`. Ctrl+C stops the server.

* Icebase 1.2.0 cannot start a new folder created by this version. It expects the password
  and token hashes in `icebase.env`. If you need to go back, restore a copy of the whole
  folder made before upgrading.
* New folders keep the heartbeat key in `icebase.env` and the password and token hashes in
  `icebase.sqlite3`. Change them in **Settings → Server**. Older folders keep the hashes in
  `icebase.env` and show them as read only. To reset all three, stop the server, delete
  `icebase.env` and start again. This also changes the heartbeat key.
* `icebase.toml` is yours to add. It holds [settings](SETTINGS.md), such as your applications.
* The databases are `icebase.sqlite3` and `release-metrics.sqlite3`. To back them up, stop the server
  and copy the folder.

On Linux and macOS only you can read the folder. On Windows it has the rights of the folder around it.
The server answers on this computer alone, at port 8787. Set `ICEBASE_PORT` for another one.

On macOS the [installer](../install.sh) puts the program in `~/.local/bin`. Run it without sudo:

```sh
curl -fsSL https://github.com/frostwire/frostwire-icebase/releases/latest/download/install.sh | sh
```

On Windows extract the ZIP and run `icebase.exe run`. The commands `setup`, `doctor`, `password`,
`token`, `mcp-config` and `uninstall` belong to the Linux service. `compare`, `copy-status` and
`backup` work on Linux and macOS.

## What changed

* The program copies itself to `/usr/local/bin/icebase`.
* A system account and group named `icebase` own `/var/lib/icebase`.
  Reports go to `icebase.sqlite3`. Heartbeats go to `release-metrics.sqlite3`.
  Each file appears on first use.
* `/etc/icebase/icebase.toml` holds [settings](SETTINGS.md). The default
  app is `app`. The server listens only on `127.0.0.1:8787`.
* Root alone can read `/etc/icebase/icebase.env` (0600). It holds the
  bcrypt password verifier, SHA-256 token digest and a random heartbeat
  key. Keep that key across restarts and moves. The private file
  `/etc/icebase/installed` tracks which files setup owns and their checksums.
* `/etc/systemd/system/icebase.service` starts at boot. It runs as
  `icebase` with a private temporary directory, a protected filesystem,
  a 256 MiB memory limit and restart on failure.

```sh
icebase doctor
```

Expect OK on each line. Doctor checks the settings, credentials, service,
free space, databases and optional site. It posts a temporary crash report
over loopback. The server reads it back and rolls back the transaction.

Open `http://127.0.0.1:8787/admin` on the server and sign in as
`admin`. From another computer you can use an SSH tunnel instead.

```sh
ssh -N -L 8787:127.0.0.1:8787 operator@server.example.com
```

Replace the login and host. The terminal stays open. Use the same local URL
in your browser. Close the tunnel with Ctrl-C.

## Applications and HTTPS

Choose a dedicated hostname. Point its DNS record at the server. Make ports
80 and 443 reachable. Install nginx and its Certbot plugin with the system
package manager. Start nginx and check that its HTTP configuration includes
`/etc/nginx/conf.d/*.conf`. Replace the example domain and prefixes.

```sh
icebase setup --yes --domain icebase.example.com \
  --app "My App=com.example." --kind desktop --app "Editor=org.example."
```

Expect the app ids `my-app` and `editor`. Names use letters, numbers,
underscores, spaces and hyphens. Begin with a letter. Spaces become hyphens.
Put `--kind` before each app that uses desktop, android or native rules.
Setup keeps previous apps, settings, data and credentials. Repeating the
same setup makes no changes. For custom settings edit the TOML directly.

Setup adds only `/etc/nginx/conf.d/icebase.conf`. It tests nginx before
reload and takes the new file back on failure. It leaves existing sites
alone. Plain HTTP requests to the app get 403 until you enable HTTPS.

```sh
certbot --nginx -d icebase.example.com
```

Expect Certbot to report a certificate and an HTTPS address. If you have
a certificate already, configure the TLS listener and certificate paths
in nginx yourself. Check the result.

```sh
nginx -t && systemctl reload nginx
curl -fsS -o /dev/null -w '%{http_code}\n' https://icebase.example.com/admin
```

Expect a successful test and HTTP 200. The site sets HSTS, limits bodies
to 128 KiB and limits dashboard POSTs per client address. It forwards a
short list of headers including Host and the HTTPS scheme. It omits client
addresses. Keep those rules if you use your own proxy. Check the upstream
port after any port change. Setup never rewrites an existing site.

Send [JSON reports and heartbeats](INGESTION.md) using your app id in
`platform`. Reports go to `/` and heartbeats to `/presence`. Expect
202 and 200 respectively.

## Change settings or credentials

Sign in at `/admin` and open [Settings](SETTINGS.md) to register an app without
a restart. **Server** controls the site name and report retention. Keep the default
of zero unless you want older reports permanently deleted. Back up first.
The installed service takes credentials from its environment. Use the commands
below to change them.

```sh
icebase check-config --config /etc/icebase/icebase.toml && systemctl restart icebase
```

Success is silent. An invalid setting gives a line number and prevents the
restart. A restart clears live counts and in-memory sessions.

```sh
icebase password
```

Expect a hidden password prompt. Press Enter to generate one. Rotation
restarts the server and invalidates remembered logins.

```sh
icebase token
```

Expect one new token. Replace the old one in each agent's secret store.
Provide it to the agent as the environment variable `ICEBASE_MCP_TOKEN`.

```sh
icebase mcp-config
```

Expect a TOML server entry for an agent such as Codex. It refers to the
variable by name. Use the local URL through a tunnel or the public HTTPS URL.

## Back up and update

Use a new filename each time. Choose a root-owned directory with room for
two copies of the databases.

```sh
icebase backup /root/icebase-before-update.tar
tar -tf /root/icebase-before-update.tar
```

Expect a private 0600 archive containing `icebase.sqlite3` and
`release-metrics.sqlite3`. The SQLite backup API takes a consistent snapshot
while the server runs. A busy writer can wait during the copy. Each database
must be smaller than 8 GiB. An unused database gives an empty snapshot.
Store a separate encrypted copy of the settings and environment file.
The archive excludes credentials. Keep both backups off the server.

Download and verify the new program as above. Keep the previous executable
until the update passes its checks. Run the **new** file from its staging directory.

```sh
./icebase setup --yes --update && icebase doctor
```

Expect a service restart for a changed binary and OK checks. Setup rolls
back failed installation steps. To return to an older compatible version,
repeat with the previous executable. Restore the matching backup if needed.

Setup writes `/etc/nginx/conf.d/icebase.conf` once and never changes it. If
yours has no `"POST:/admin"` line, sign-in at `/admin` skips the limit of five
tries a minute per address. Copy the `"POST:/admin.php"` line in the same
`map`, change the address to `"POST:/admin"`, and add
`proxy_set_header Accept $http_accept;` beside the other `proxy_set_header`
lines so that `/` opens the dashboard. Then run `nginx -t` and reload nginx.

## Restore or move

On a new server install Icebase first. Stop the old writer before the final
backup if you need every report. Transfer the archive, TOML and private
environment file through an encrypted channel. Use a trusted archive.
Keep the new server's own installation record. Run these steps on the
destination in one root shell.

```sh
systemctl stop icebase
cd /var/lib
stage=$(mktemp -d ./icebase-restore.XXXXXXXX)
tar -xvf /root/icebase-before-update.tar -C "$stage" icebase.sqlite3 release-metrics.sqlite3
```

Expect the two database names. Stop if either is missing. Keep the old
directory until you verify the restored data.

```sh
chown icebase:icebase "$stage" "$stage"/*.sqlite3
chmod 700 "$stage"
chmod 600 "$stage"/*.sqlite3
test ! -e icebase-previous && mv icebase icebase-previous && mv "$stage" icebase
```

Success is silent. If `icebase-previous` already exists, move that copy to
safe storage first. For a move, restore the matching settings and credentials
from the private copies you transferred.

```sh
install -o root -g root -m 644 /root/icebase.toml /etc/icebase/icebase.toml
install -o root -g root -m 600 /root/icebase.env /etc/icebase/icebase.env
```

Expect no output. Skip these two commands when the original files are still
in place. Use the same app ids and heartbeat key.

```sh
icebase check-config --config /etc/icebase/icebase.toml && systemctl start icebase
icebase doctor
```

Expect OK checks. Sign in and check an old issue. On a move, switch DNS
and set up HTTPS on the destination. Retire the original server only after
the new one accepts reports.

## Remove Icebase

```sh
icebase uninstall
```

Expect the service to stop. Setup's unchanged program, unit and nginx site
are removed. Data, settings, the environment file and account remain for
a later installation. Keep a separate executable to reinstall or purge.

```sh
./icebase uninstall --purge
```

This also deletes the two databases, unchanged managed settings and secrets.
It removes the account when the data directory is gone. Expect a list of
anything left behind, including sites changed by Certbot. Review those sites
before removing them manually. Certificates and backups stay in place.

## If a check fails

```sh
systemctl status icebase --no-pager
journalctl -u icebase -n 30 --no-pager
```

Expect an active service or a startup error. For a busy port, set a free
`port` before the first app in the TOML file. Update your proxy and restart.
For permission errors check the owner of the data directory and the mode
of the environment file. Restore a lost key from your private copy.

```sh
df -h /var/lib/icebase
nginx -t
```

Look for at least 64 MiB free and a successful nginx test if you use nginx.
Free disk space before retrying. For a failed database check, stop the
service and restore a known good backup. If setup reports incomplete rollback,
inspect the named files and service status before retrying. Keep secrets out
of support messages.
