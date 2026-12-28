# Icebase design

Icebase is a server you run yourself. Java applications send it anonymous reports of crashes and
frozen windows, and a heartbeat that says how many copies are running. It groups the reports into
issues, shows them on a dashboard, and gives them to coding agents through MCP.

It already works for FrostWire, written in PHP. This project is the rewrite in
[Blood](https://github.com/anomalyco/blood), for every Java developer.

Status: design. No server code exists yet.

## Goals

1. **Same behaviour as the PHP server**, proven by one test suite that runs against both
   ([PARITY.md](PARITY.md)). It opens the existing databases without a migration.
2. **Installed with one command**, on a small server, next to whatever runs there already.
3. **Far fewer resources**: one process, no PHP, no Redis. We publish measurements, not guesses.
4. **Private by design.** No IP addresses, user agents, device or installation identifiers, logs or
   exception messages. Reports with unknown fields are refused, so a client can't send them by accident.

## Parts

| Part | What it is |
|---|---|
| `icebase` | One program: the server, the setup and the administration commands |
| `icebase-client` | A Java library without dependencies that catches, groups, limits and sends reports |
| `tests/parity` | The tests that both servers have to pass |

## Installation

```sh
curl -fsSL https://ADDRESS/install.sh | sh     # downloads the program, checks its SHA-256, starts setup
```

The address is not decided. The script does nothing else, so it can be read in a minute, and the
documentation shows the same steps by hand.

`icebase setup` in a terminal opens a few screens:

1. The applications that report: a name, a platform and the packages that are yours, such as `com.example.`
2. The address: a domain behind nginx, or only this computer
3. The dashboard password: typed or generated
4. A summary of every file and service it is about to create, then a yes or no

Without a terminal, or with `--yes`, it asks nothing:

```sh
icebase setup --yes                            # defaults: one application, 127.0.0.1:8787, generated password
icebase setup --yes --domain icebase.example.com --app "My App=com.example."
```

The generated password and MCP token are shown once and stored only as hashes. `--dry-run` prints
what would change. Running setup again keeps the data and the settings. `icebase uninstall` removes
the program and the service, and leaves the data unless told otherwise.

Setup creates a system user, `/etc/icebase/icebase.toml`, `/var/lib/icebase` and a systemd service
with the usual restrictions. If nginx is installed it writes one new site file, runs `nginx -t`, and
reloads only if that passes; otherwise it takes its file back. It never edits an existing file. A
certificate is left to the tools that are there, with the command to run.

| Command | |
|---|---|
| `icebase serve` | Run the server |
| `icebase setup`, `icebase uninstall` | See above |
| `icebase doctor` | Check settings, database, disk space, nginx and a report from end to end |
| `icebase password`, `icebase token` | Replace the dashboard password or the MCP token |
| `icebase backup FILE` | A consistent copy of the databases while the server runs |
| `icebase mcp-config` | Print what to add to a coding agent |

## What becomes a setting

FrostWire's names are in the PHP code. Here they are settings, and FrostWire's own settings file is
one of the examples:

- the applications: name, platform, wording
- the packages that count as the application's own, which issue titles and grouping need
- the classes of the reporter itself, which are left out of titles
- the stalls that are accepted but not stored; those of the JDK's own Windows toolkit are built in
- stalls that start as ignored
- extra fields an application may send, each with its type and limits

With FrostWire's settings the parity tests have to pass unchanged.

## The Java library

```java
Icebase.start(Icebase.at("https://icebase.example.com")
        .app("My App", "1.4.2", 142)
        .platform("desktop"));
```

- Java 11 and later, and Android, without dependencies
- Uncaught exceptions; a frozen Swing or Android main thread; the heartbeat
- Never blocks or breaks the application: a bounded queue, a limit per hour, one background thread
- Exception messages are never sent, only classes and stack frames
- `Icebase.enabled(false)` for the application's own opt-out setting, and documentation on telling
  users about it
- `Icebase.preview()` returns the exact JSON that would be sent

It is written for this project. FrostWire's own reporter is GPL and full of its own details, so it
is the reference for behaviour and no code is copied from it unless its author relicenses it.

## Blood is young

Its first public release was on 2026-12-22, and its authors warn that everything will change and that
its cryptography has not been audited. So:

- **One exact compiler version** is pinned. Updating it is a change of its own, with all tests.
- **nginx or another proxy does HTTPS.** The server listens on 127.0.0.1 unless told otherwise.
- **SQLite is the C library**, compiled in. Blood has its own, but these are people's databases.
- **Passwords, HMAC and random numbers come from established C libraries**, not `std.crypto`.
- **C calls sit in one small package**, the only one allowed to make them.
- **A trap ends the process**, so systemd restarts it, and the tests send it hostile input. Live
  counts are kept in memory and return within a minute; everything else is in SQLite.
- **The parity tests don't care about the language.** If Blood doesn't work out, they and the design
  are worth the same for another one.

## Order of work

1. Parity tests that pass against the PHP server
2. A trial of the risky parts: SQLite, password hashes and HTTP in one static Linux program, with memory and speed measured
3. Reports, heartbeat and MCP
4. The dashboard
5. Settings for applications other than FrostWire
6. `setup`, `doctor`, `backup`, the install script and the server guide
7. The Java library
8. FrostWire's own server: a shadow first, then the switch (see below)
9. This repository becomes public, and the first release

Steps 3 and 7 can overlap.

## Shadow, then switch

The repository stays private until this server has replaced the PHP one in production.

Before that, both run side by side on the same requests. nginx's `mirror` sends a copy of each report
and heartbeat to the new server and ignores its answer, so clients always get PHP's:

- Only `POST /` and `POST /presence.php` are mirrored. The dashboard and MCP are not, because a status
  change must be made on purpose. They are compared by asking both servers the same questions.
- The shadow starts with a copy of the databases and never writes to the real ones. A reopened or
  closed issue is copied over by the comparison, not by the mirror.
- The copy has no client address in it, as with PHP.
- The mirrored request has a timeout of one second and the shadow has its own memory limit, because
  nginx keeps a client's connection until the copy is done, and both servers share a machine.
- The shadow's dashboard has its own subdomain, behind the same sign-in.

`icebase compare` runs once a day and says what differs:

| Compared | How |
|---|---|
| Reports | Both must have stored, dropped or refused the same ones. Stored ones are matched by their nonce, and every column has to be equal |
| Issues | Fingerprint, title, status, counts, first and last seen |
| Release metrics | Every finished hour and day. A heartbeat at the turn of the hour may count in the next one; the difference is shown, not hidden |
| Dashboard and MCP | The same pages and calls, apart from times and tokens |
| Refused requests | Counted by status on each side, never stored |
| Resources | Memory, processor time and response time of each |

A request that nginx could not deliver to the shadow would look like a difference, so the number of
restarts and timeouts is part of the report.

The switch comes after seven days in a row without an unexplained difference. Then the roles swap: the
new server answers, and PHP gets the copy for another week. Going back is one line in nginx.
