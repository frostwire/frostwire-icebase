# Icebase

Icebase groups anonymous crash and freeze reports into issues. A dashboard
shows which releases are affected and how many apps are running. A coding
agent can read and manage issues through MCP. One program serves all three
interfaces and stores the data in SQLite on your own Linux server.

## Install

From this checkout, build for Linux with [Blood 0.0.25 and musl](docs/INGESTION.md#static-linux-builds).
On the target server, run the matching program as root under systemd.

```sh
./icebase-linux-$(uname -m) setup
```

Press Enter for one Java app and local access. Save the generated password
and token when they appear. Sign in as **admin** at
`http://127.0.0.1:8787/admin.php` on that server. Run `icebase doctor` to
check the installation. The download address is still a placeholder.

## Connect an app

Use the application id shown by setup as `platform`. With defaults it is
`app`. Send JSON reports to `POST /` and heartbeats to `POST /presence.php`.
Use a fresh random session id on each launch. Use HTTPS for remote apps.
The [Java client](docs/JAVA.md) catches crashes and detects Swing freezes.
Spring integration, server freeze detection and Android come later.
For other clients see the
[wire format](docs/PARITY.md) and [application settings](docs/SETTINGS.md).

[Installation, HTTPS and backups](docs/INSTALL.md) ·
[Server and MCP](docs/INGESTION.md) · [Shadow and compare](docs/SHADOW.md) · [Design](docs/DESIGN.md) ·
[Dependencies](DEPENDENCIES.md) · [MIT license](LICENSE)
