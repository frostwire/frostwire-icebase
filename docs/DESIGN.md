# Icebase design

Icebase is a server you run yourself. Java applications, on servers and on desktops, send it
anonymous reports of errors, crashes and freezes, and a heartbeat that says how many are running. It groups the reports into
issues, shows them on a dashboard, and gives them to coding agents through MCP.

It already works for FrostWire, written in PHP. This project is the rewrite in
[Blood](https://github.com/anomalyco/blood), for every Java developer.

[Reports, presence, MCP and the dashboard](INGESTION.md) and
[application settings](SETTINGS.md) are implemented. [Setup](INSTALL.md) is available. The [Java core and Swing adapter](JAVA.md) and [Android adapter](ANDROID.md) are available locally.

## Goals

1. **Same behaviour as the PHP server**, proven by one test suite that runs against both
   ([PARITY.md](PARITY.md)). It opens the existing databases without a migration.
2. **Installed with one command**, on a small server, next to whatever runs there already.
3. **Far fewer resources**: one process, no PHP, no Redis. We publish measurements, not guesses.
4. **Private by design.** No IP addresses, user agents, device or installation identifiers or raw logs.
   An opt-in [logs app](LOGS.md) accepts a masked template of up to 200 UTF-8 bytes and an optional
   file suffix with line or Rust target. Names and secrets that look like ordinary words can survive
   masking. Use neutral origins and set `words = "no"` to omit templates. Locations can still identify a project.
   For a missing class, the app may send the full error message as the class name if it fits the class name format and has at most 200 characters. It sends no other error messages.
   Reports with unknown fields are refused, so a client can't send them by accident.

## Parts

| Part | What it is |
|---|---|
| `icebase` | One program: the server, the setup and the administration commands |
| `icebase-client` | One small jar without dependencies that catches, groups, limits and sends reports |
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
| `icebase serve [--config FILE]` | Run the server |
| `icebase check-config [--config FILE]` | Validate the file and port, then exit |
| `icebase setup`, `icebase uninstall` | See above |
| `icebase doctor` | Check settings, database, disk space, nginx and a report from end to end |
| `icebase password`, `icebase token` | Replace the dashboard password or the MCP token |
| `icebase backup FILE` | A consistent copy of the databases while the server runs |
| `icebase mcp-config` | Print what to add to a coding agent |

## What becomes a setting

[The dashboard and TOML file](SETTINGS.md) register applications and their reporting rules.
The server reads the file before listening. Dashboard changes update a shared Blood service
for validation, grouping, the dashboard and MCP after the database commit. With no entries there is one Java app,
`app`. The [Java example](../examples/java.toml) registers a server and a Swing application.

The wire field `platform` and the SQLite column of that name hold the application id.
The kind selects the report format. The first app is the default for the dashboard
and release metrics. Unknown ids are refused before storage. The
[FrostWire example](../examples/frostwire.toml) preserves the original ids, issue keys,
extra fields, live counts, wording and release rules. All 41 parity cases use it.

## The Java library

Most Java developers write server applications, so the design starts there. Desktop and Android use
the same core.

### Adding it

One line in the build and one environment variable. The jars are in FrostWire's Maven repository, see the [Java guide](JAVA.md).

```groovy
repositories { maven { url 'https://dl.frostwire.com/maven' } }

implementation 'com.frostwire:icebase-client:1.3.0'
```

```sh
ICEBASE_URL=https://icebase.example.com
```

Spring Boot and servlet containers need nothing more. Other applications call `Icebase.start()` first
thing in `main`. Without changing the build at all, the same jar works as an agent:

```sh
JAVA_TOOL_OPTIONS=-javaagent:/opt/icebase-client.jar
```

| Variable | Default |
|---|---|
| `ICEBASE_URL` | None. Without it the library does nothing, so a developer's own computer stays silent |
| `ICEBASE_APP` | `spring.application.name`, or the title in the jar's manifest |
| `ICEBASE_VERSION` | The version in the jar's manifest |
| `ICEBASE_PACKAGES` | The package of the main class, such as `com.example.` |
| `ICEBASE_ENVIRONMENT` | `production` |
| `ICEBASE_KEY` | None. Needed only if the server asks for one |
| `ICEBASE_STUCK_SECONDS` | `30` for a request, `5` for a user interface |
| `ICEBASE_ENABLED` | `true` |

Every variable is also a system property (`icebase.url`) and a method, for applications with their own
settings. A method wins over a property, and a property over a variable. A wrong value is logged once
and never stops the application.

### Errors on a server

Frameworks catch the exceptions of a request and answer 500, so the handler for uncaught exceptions
never sees them. The library takes them from:

- Spring MVC and WebFlux, through auto-configuration
- a servlet filter, for `javax` and `jakarta`
- uncaught exceptions of any thread, and tasks of an executor whose result nobody reads, where it wraps it
- `Icebase.report(exception)`, for everything else
- optionally, exceptions logged as errors with Logback, Log4j 2 or `java.util.logging`

An exception seen in two of these places counts once.

### Freezes on a server

A frozen window blocks one user. On a server the same happens in several ways, and each is a report
with the stack that explains it:

| Kind | What it means | How it is found |
|---|---|---|
| `stuck_request` | A request has been running for 30 seconds | The filter notes when each starts; a watcher samples the stack of one that is late |
| `blocked_event_loop` | A Netty or Vert.x event loop did not come back, so all of its connections wait | A tiny task is posted to each loop, as we do for the Swing event dispatch thread |
| `pool_exhausted` | Every thread of a pool is busy and work is queueing | Pools that are registered or found through Spring; the report has the stack that most threads share |
| `deadlock` | Threads wait for each other for ever | The JVM's own detection, once a minute |
| `process_stall` | The whole JVM stood still: garbage collection, swapping or no processor time | A timer that wakes up late, and the collector's own times |
| `ui_freeze` | The Swing event dispatch thread or Android's main thread is blocked | As in FrostWire today |

Several samples are taken, and a report is made only if they agree on where it is stuck. One that waits
where it should, such as a long poll, an SSE stream or a WebSocket, is not stuck; those are recognised
or excluded by path pattern. The path itself is never sent, only the handler's class and method.

Virtual threads don't run out and don't show in all of the JVM's tools, so for them only
`stuck_request`, `deadlock` where the JVM can see it, and pinning are reported.

### Adapters

The core knows how to group, limit, store and send. What it watches comes from adapters, and an
application turns on only those it needs:

| Adapter | Watches |
|---|---|
| `server` | Requests, event loops, pools, deadlocks, process stalls |
| `swing` | The event dispatch thread |
| `android` | The main thread, crashes, and why the system ended the last run |

The Android adapter is installed explicitly. The three are
drawn from what FrostWire's desktop application already does in production:

| In FrostWire | Becomes |
|---|---|
| Reports are written to a folder first and sent later, so a crash while offline isn't lost | Core |
| Equal reports are held back, with a limit for each kind | Core |
| A heartbeat each minute with a random number for this run | Core |
| Event dispatch thread sampling, with the CPU and collector figures that explain a stall | `swing`, and the figures for all |
| The opt-out setting | Core |
| Font, warm-up and search index details | FrostWire's own extra fields |

**FrostWire Desktop will use the `swing` adapter** instead of its own reporter when the servers are
switched. Versions that are already installed keep sending today's format, so the server has to accept
both for as long as they are in use.

### Android

The [Android adapter](ANDROID.md) reports exits and can supply a full
R8 map ID. Older clients can still send empty-stack crashes.

#### Android exit ingestion

Android apps can send `report_type = process_exit` in the Java envelope.
Require `reason` in `native,low_memory,excessive_resource,initialization,foreground_service`
and `importance` in `foreground,foreground_service,visible,perceptible,service,cached,gone,unknown`.
Count one exit per accepted report. Keep ANRs in strictmode. A foreground
service ANR is one ANR, without a second exit. Never infer a Java exception
or charge the new session for an earlier exit.

Only native exits may include `native_frames`, a list of 0–64 objects
from the crashing thread in leaf-first order. Exactly four keys per frame.
`library` is a basename of 1–128 ASCII letters, digits, dot, underscore,
plus or hyphen. `function` is 0–200 ASCII symbol characters (letters,
digits, space and `_$.:<>,~ *()&+[]-`). `build_id` is 0–128 lowercase hex
digits. `rel_pc` is an unsigned offset in 1–16 lowercase hex digits.
Use the existing 64 KiB cap. No absolute PCs, paths, logs, register values,
description or thread names. Validate everything before storage.

Group by SHA-256 of the pipe-separated type, app and reason, ignoring
importance. For native crashes append up to eight library, build ID and
relative PC triples in order. Skip frames whose library is `unknown`.
If none remain, use the same key as a native crash with no frames.
Without a build ID include app build as
a fallback. Title by reason, for example “Low memory” or “Native crash in
libdemo.so at draw”, falling back to the relative PC then the reason.
Escape labels on display. Retain the importance distribution per issue.

#### R8 translation before grouping

[Pack and upload](ANDROID.md#read-minified-stacks) run on macOS and
Linux. The packer reads mapping.txt once, keeps one pending record and
checks the SHA-256 of the bytes following the R8 hash line against both
the hash and the full map ID. It accepts R8 mapping format 2.2 with
64 KiB lines, ASCII class names up to 200 bytes and methods up to 160.
It drops fields, paths, source files and comments. It retains moved
owners, synthesized markers, ranges and inline order. It accepts residual
signature and rewriteFrame annotations but does not infer signatures or
apply exception-specific rewrites. Outline methods and call sites are
marked synthesized. Only outline methods carry the extra `outline` flag.
They remain visible but do not affect the issue key or title.
Icebase does not adjust the caller position using a
neighboring frame. The packer counts and skips unknown metadata lines.

The transport format is simpler than a sorted dictionary with delta
encoding. IBMAP1 starts with a 256-byte header. A SHA-256 covers the
remaining bytes, including the magic, little-endian count, offsets and
size, app, build, map ID and compiler version. Class and method records
follow in source order. A class supplies the default owner. The packer
rereads its output to finish the digest. There are no external sort runs
or references between tables.

The server checks each [upload chunk](INGESTION.md#android-reports-and-maps)
and builds its own SQLite index in a private temporary file, using the
existing SQLite library. It never opens a supplied database. A hard link
installs the completed file under a digest of app, build and full ID
without overwriting a working index. Repeating the upload replaces a
damaged or outdated index that cannot prepare the lookup queries.
The index trades disk space for bounded packing
memory and incremental work in the single server thread.

The index keeps class names even for classes with no methods. Icebase
translates the exception, cause and missing class as well as both stacks
before grouping. It preserves tags and includes mapped causes and missing
classes in the issue key. A class absent from an open map passes through
unchanged, as system classes do. If the class is known but the method
has no entries, Icebase restores the class and keeps the method and line.
For methods with entries, Icebase adds the position
offset to a linear range, keeps constant lines and expands inline chains
innermost first. It checks at most 4,096 candidates per class and method,
16 entries per chain and 64 output frames per stack. If the map is missing
or a known class has no unique match within those limits, Icebase keeps
the original frame and marks it `unresolved`.
An unresolved report includes the map ID in its issue key. The original
fields and a server-generated `_r8` snapshot share one report row. This
keeps older titles and fingerprints stable across uploads.

#### Measurements

On Apple Silicon, three loopback uploads of a 33,093,884-byte packed
R8 map blocked the server thread in the final SQLite COMMIT for 32.1,
25.1 and 21.2 ms, timed with a monotonic clock around the call. A GET
on a second warm connection sent about 1 ms after the final chunk took
33.3, 87.7 and 23.1 ms respectively, including scheduling and other
upload work. The idle GET took 0.19 ms. Disk and load affect these times.

For the same R8 9.5.29 map, we sampled 3,200 non-synthesized ranges
with positive positions and valid report names, using the first position
in each range. For 3,189 inputs, the classes, methods, lines and inline
order matched SDK retrace 9.0.32. Icebase marked 11 unresolved.

Before the class index was added, on Apple Silicon with a release build, `python3 tests/maps.py --large`
generated 71,303,487 bytes (68 MiB). One run of the packer took 1.38 s
and 2,932,736 bytes peak RSS. It produced 44,212,063 bytes. Upload over
loopback including indexing took 5.10 s with 5,144,576 bytes peak RSS
for the upload command. These are macOS `/usr/bin/time -l` measurements,
excluding fixture generation and server memory. The index used
91,648,000 bytes. The test reads the last generated class back.
The minified sample with R8 9.5.29 packed 158,665 bytes into 73,363.
The APK's `a.a:2` and its caller `e.b:8` became `ActivityState.active:9`,
`ActivityState.activity:12` and `AndroidRuntime.change:90`.

### Counting

Crash-free sessions suit an application that people open and close. A server runs for weeks, so its
releases are compared by error-free requests, stuck requests per million, and error-free hours of
running instances. The heartbeat carries only totals for the last minute.

### Rules

- Never slows down, blocks or breaks the application: one daemon thread, a bounded queue, a limit per
  minute, and equal errors are counted instead of being sent again
- No dependencies, and no bytecode is changed; the agent only starts the library
- Java 8 and later for the core, as many company servers still run it
- See [the Java privacy notice](JAVA.md#tell-users-and-provide-a-switch) for the missing class rule.
- `ICEBASE_PREVIEW=true` logs the exact JSON instead of sending it
- Desktop applications should tell their users and offer a switch; the documentation has a text for it

This library is written for this project. FrostWire's own reporter is GPL and full of its own details,
so it is the reference for behaviour, and no code is copied from it unless its author relicenses it.

### What the server needs for it

Only applications of kind `server` may send the freeze kinds above and request counters. What other
applications send and store is unchanged. The fields are in [INGESTION.md](INGESTION.md).

## Blood is young

Its first public release was on 2026-12-22, and its authors warn that everything will change and that
its cryptography has not been audited. So:

- **One exact compiler version** is pinned. Updating it is a change of its own, with all tests.
- **nginx or another proxy does HTTPS.** The server listens on 127.0.0.1 unless told otherwise.
- **SQLite is the C library**, compiled in. Blood has its own, but these are people's databases.
- **SHA-256 and HMAC use the same [vendored C code](../DEPENDENCIES.md)** on every system.
  Both platforms use the vendored Openwall implementation for password verification.
- **C calls sit in one small package**, the only one allowed to make them.
- **A trap ends the process**, so systemd restarts it, and the tests send it hostile input. Live
  counts are kept in memory and return within a minute; everything else is in SQLite.
- **The parity tests don't care about the language.** If Blood doesn't work out, they and the design
  are worth the same for another one.

### The trial

Step 2 below, done on 2026-12-27 with Blood 0.0.25: a small server that takes reports, stores them in
SQLite 3.55 and checks a PHP password hash. It is one static Linux program of 2 MB. Measured in an
arm64 container on a Mac, not yet on an x86-64 server:

| | |
|---|---|
| Memory when idle | 4 MB |
| Memory after 20,000 reports of 4 KB | 9 MB |
| Time for these over 8 connections, each stored on its own | 1.4 s |
| One password check at cost 10, during which nothing else is answered | 49 ms |

Hashes that PHP made (`$2y$`) work with musl's `crypt()`. Bodies that are too large, broken UTF-8, JSON
nested 60,000 deep and an unusable hash each got a clean refusal, and 500 uploads that never finished
delayed nobody. Real reports take more work than this, so the numbers are a lower bound.

What it means for the build:

- Building for Linux needs musl's headers and static libraries: `musl-dev` on Ubuntu.
- `SIGTERM` ends the process at once. That is safe with SQLite, but a report being received is lost, and
  the application has to send it again.
- The server has one thread, so sign-in attempts need a limit before the password is checked.

## Order of work

1. Parity tests that pass against the PHP server
2. A trial of the risky parts: SQLite, password hashes and HTTP in one static Linux program, with memory and speed measured (done, see above)
3. Reports, heartbeat and MCP (done)
4. The dashboard (done)
5. Application settings (done)
6. `setup`, `doctor`, `backup`, the install script and the server guide (done)
7. The Java library: the core and the `swing` adapter from FrostWire's experience, then `server` and Spring Boot (done, except exceptions from logs and executor tasks)
8. FrostWire's own server: a shadow first, then the switch (see below). `compare` and `copy-status` are done, see [SHADOW.md](SHADOW.md)
9. The jars on dl.frostwire.com, and the first release of the server with packages (the repository is public)
10. Validate the Android adapter beside Firebase before replacing it

Steps 3 and 7 can overlap.

## Shadow, then switch

The PHP server stays in charge until this one has replaced it in production.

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
| Reports | Both must have stored, dropped or refused the same ones. Every column has to be equal, and the time received within five seconds. The nonce is not stored, so equal reports are matched by number and time |
| Issues | Fingerprint, title, status, counts, first and last seen |
| Release metrics | Every finished hour and day. A heartbeat at the turn of the hour may count in the next one; the difference is shown, not hidden |
| Dashboard and MCP | The same pages and calls, apart from times and tokens |
| Refused requests | Counted by status on each side, never stored |
| Resources | Memory, processor time and response time of each |

A request that nginx could not deliver to the shadow would look like a difference, so the number of
restarts and timeouts is part of the report.

The switch comes after seven days in a row without an unexplained difference. Then the roles swap: the
new server answers, and PHP gets the copy for another week. Going back is one line in nginx.
