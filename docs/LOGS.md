# Local error logs

For Linux. A background `icebase watch` reads logs beside their writers. Run one in the container
for PHP and nginx and another on the host for Rust and cron. Both can report to one Icebase app. Give
each input a distinct, stable `origin`. Nothing runs in the page request.

## Setup

With Icebase installed and the receiver behind HTTPS, use these five commands. Run the first two on the
receiver. The registration command adds a `logs` app, keeps a SHA-256 digest and creates a private file
with a fresh report key. Provision that file securely on each watcher as `/etc/icewatch/key`. Run the
last three as the unprivileged service account on each machine.

```sh
icebase logs add news --key-out news.key
systemctl restart icebase
icebase watch init
icebase watch --check
icebase watch
```

`init` creates private state storage and a settings file. Edit it before checking. Use the actual PHP
version's file, one input per nginx error file and one per cron file. Split this example between
machines. Paths and units are invented.

```toml
platform = "news"
url = "https://errors.example.org/"
key_file = "/etc/icewatch/key"

input = [
  { origin = "web", source = "php", file = "/var/log/site/php.log", warnings = "yes" },
  { origin = "proxy", source = "nginx", file = "/var/log/nginx/error.log", ignore = ["access forbidden by rule"] },
  { origin = "index", source = "rust", unit = "index.service" },
  { origin = "jobs", source = "text", file = "/var/log/jobs/import.log", words = "no" },
]
```

Grant read access including after rotation. Reading the system journal needs membership in
`systemd-journal`, which can read the **entire journal**. Unit selection only filters output.
Use `source = "journal"` with an explicit unit or `system = "yes"` for system errors. No journal namespaces.

`--check` reports readability per input and previews the last 20 error entries as they would leave the
machine, marking ignored entries. Use the real parser, masking and settings, respecting `words = "no"`.
Send nothing and leave positions and queues untouched. Review before enabling the service.

## Parsing

Match headers at the start except for the explicit text markers. Strip framing before cleaning. A new
header ends an entry even when its level is filtered. Map accepted severities to error, or warning with
per-input `warnings = "yes"`.

| Source | Recognize | Keep |
|---|---|---|
| php | Optional bracketed date with or without zone, optional site tag, PHP Fatal error, Parse error, Uncaught or Warning | Message and trailing file/line from `in … on line N` or `in …:N`. Fold Stack trace, # frames and thrown-in lines into one event. |
| php | FPM `WARNING: [pool www] child 123 said into stderr: "..."` | Unwrap once and parse inner PHP, otherwise use outer level. Discard incomplete wrappers at the 1024-character cut and count the loss. |
| php | WordPress database error, or tagged error with explicit severity | Keep diagnostic before query. Skip notices, unlevelled debug prints and slow logs. |
| nginx | Date, time, bracket level, pid#tid, colon, optional *connection | One line for error, crit, alert, emerg or optional warn. Remove suffix starting at `, client:`. Skip access logs. |
| rust | `[time ERROR app::index] message` or `time ERROR app::index: message` | ERROR or optional WARN, target and message. For JSON take level, target and one string message at root or under fields. |
| rust | `thread 'main' panicked at src/x.rs:10:5:` | Error with file and line, omit column. Take inline or next-line detail, else “panicked”. Skip backtrace. |
| journal | journalctl JSON, decimal PRIORITY 0–3, optionally 4 for selected units | Read MESSAGE as a string or an array of bytes. Save __CURSOR locally. |
| text | Standalone case-sensitive ERROR, FATAL, CRITICAL or panicked | One error per marked line. Strip prefix through marker, retaining panicked if present. Ignore ordinary cron output. |
| text | `Traceback (most recent call last):` | One error from the final exception line only. Suppress markers inside the traceback. |

Spawn `journalctl --follow --output=json --no-pager` with a fixed argument for each configured unit, or
`--priority=err` for the system. For Rust units parse MESSAGE by Rust rules regardless of priority,
including adjacent panic records. Bound JSON to depth 8 and 128 members, except that a journal
MESSAGE byte array is bounded by the 64 KiB line limit. Reject duplicate keys. Decode malformed
UTF-8 with replacement characters and mask each word containing one. Hold incomplete lines until LF.
Flush complete pending entries at the next boundary or after two idle seconds. Never join across files or units.

## Database logs

Add entries like these to `input`.

```toml
  { origin = "db", source = "mysql", file = "error.log", warnings = "yes" },
  { origin = "cache", source = "redis", file = "cache.log" },
```

Give the watcher access **only to the error log** of MySQL 8 or MariaDB. Never point it at the
general or slow query log, even for a preview. Those contain private SQL. File names are arbitrary,
so enforce that boundary with file permissions. For containers keep query logging out of both
output streams. The parser matches a timestamp, numeric thread and severity in order, skips notes
and system messages and discards the entire diagnostic. It keeps a leading six-digit `MY-` code
or uses a fixed category such as “Access denied”. This protects even unquoted names and SQL
fragments. Unknown errors without a code group together. Set `words = "no"` to drop even the code.

Redis and Valkey have no error level. Among lines marked `#`, count recognized persistence
failures, memory exhaustion, MISCONF, failed listener binds and crashes as errors. Persistence
detection uses keywords and can miss failures such as a bad RDB checksum. Other `#` lines are
warnings, off by default. Ignore ordinary status, verbose and debug lines. Fold a bug report
through its end banner or idle timeout, subject to the entry limit. Only fixed labels leave
the parser. For both databases, `ignore` matches these labels or codes.
Counts track matching log lines, so when Redis logs two lines for one failed bind or background save, it counts twice.

## Docker on Linux

| Way to read | Access and trade-off |
|---|---|
| Daemon [json-file](https://docs.docker.com/engine/logging/drivers/json-file/) | A carefully scoped file grant could expose only that container's raw output. Rotation and recreation complicate permissions. Docker reserves these files for the daemon. Never grant access to the whole data directory. |
| `docker logs --follow` | Convenient live streams, but the usual rootful [Docker socket or docker group](https://docs.docker.com/engine/install/linux-postinstall/) grants root on the host. A read-only socket mount still permits API requests. |
| [journald driver](https://docs.docker.com/engine/logging/drivers/journald/) (used here) | No socket or daemon directory. Reuse journal cursors and the unprivileged watcher. System journal membership exposes the **entire journal**, including unrelated private messages. Filtering grants no isolation. |

Have the operator create the container with `--log-driver=journald` and supply its full ID.
Icebase also requires the journal's [trusted fields](https://www.freedesktop.org/software/systemd/man/latest/systemd.journal-fields.html)
`_SYSTEMD_UNIT=docker.service` and `_COMM=dockerd`. Other daemon units are unsupported.
Both `CONTAINER_ID_FULL` and the 12-character `CONTAINER_ID` must match.
[Moby](https://github.com/moby/moby/blob/master/daemon/logger/journald/journald.go) can overwrite
built-in fields with selected labels or environment variables. On every container, avoid
logging attributes whose normalized names collide with reserved fields such as `CONTAINER_ID`,
`CONTAINER_ID_FULL` or `CONTAINER_PARTIAL_*`. Overwriting both IDs can still misroute output.
Generic journal and Rust unit inputs skip records carrying `CONTAINER_ID_FULL`, even for
system errors. This keeps container stderr out of the generic preview and reports.
Update the local setting after recreation. Replace the invented 64 lowercase hex digits below.

```toml
  { origin = "worker", source = "docker", container = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", parser = "rust" },
```

Use one of `php`, `nginx`, `rust`, `text`, `mysql` or `redis` as `parser`. Both stdout and stderr
go through that parser, including its warning, location and ignore rules. Journal priority does
not decide severity. Use one complete line per message. Keep messages under about 4 KiB.
[journalctl](https://www.freedesktop.org/software/systemd/man/latest/journalctl.html) replaces
large fields with JSON null. Icebase keeps the cursor and counts an omitted message as a loss
only for the matching container. It discards [Docker fragments](https://github.com/moby/moby/blob/master/daemon/logger/journald/journald.go)
independently and counts one loss when ordinal 1 arrives, even if the message was omitted.
These losses are saved with the cursor and do not discard a pending error. Traffic from
other containers does not extend the two-second wait for more lines. Reports
say `docker` and use your origin. Container IDs, journal fields and cursors stay local.

The same journal reader also checks kernel OOM records naming that Docker cgroup and explicit
death or forced-stop messages from dockerd in docker.service naming the full ID. These produce
fixed errors. This is best effort. A forced stop need not be a crash. Normal exits, silent
deaths and kills without a matching record are invisible. Journal retention can leave gaps.

### Files inside a container

If a program writes only to files inside a container without a log volume, run `icebase watch`
inside it as a dedicated unprivileged user. Give that user read access only to those logs,
including replacements, and a private working directory for its settings, key and `.icewatch`
state. Use persistent storage for state if the container can be recreated. Run `watch --check`
as that user first. The logging driver can stay unchanged.

A trusted host service can supervise [`docker exec`](https://docs.docker.com/reference/cli/docker/container/exec/)
with `--user` and `--workdir`. Keep it attached and retry when the container restarts.
Only the host service needs Docker access, which grants host root with a rootful daemon.
Never give the watcher the socket. Alternatively, bind-mount a dedicated log directory
and let an unprivileged host watcher read it.

Icebase refuses root to limit what a misconfigured watcher can read. It rejects symlink
components such as [`/proc/<pid>/root`](https://man7.org/linux/man-pages/man5/proc_pid_root.5.html).
A restart can leave an open descriptor on the old file, and a reused PID can point at
another workload.

## Amazon RDS

Run a separate scheduled job with the [AWS CLI](https://docs.aws.amazon.com/cli/latest/reference/rds/download-db-log-file-portion.html).
Icebase needs no AWS credentials. Grant the job only `rds:DownloadDBLogFilePortion` on the
specific DB instance ARN. Add `rds:DescribeDBLogFiles` only if discovering rotated names.
[RDS IAM permissions](https://docs.aws.amazon.com/service-authorization/latest/reference/list_amazonrds.html)
scope access to the instance, **not an individual file**. Restrict the job to the engine's
error log by exact name. Never fetch general or slow logs.

```sh
aws rds download-db-log-file-portion --db-instance-identifier "$INSTANCE" \
  --log-file-name "$ERROR_LOG" --starting-token 0 --output json
```

```toml
  { origin = "managed", source = "mysql", file = "engine.log", snapshot = "yes" },
```

Start with an empty private file and let the watcher mark EOF. Serialize runs. Decode
`LogFileData` locally, keep only LF-terminated lines and verify the previous download is an
exact prefix. Append only the new suffix, or write the entire cumulative file to a private
sibling, sync and rename it over the watched file. Publish only successful downloads. Keep
a durable position per remote log generation and reconcile it with the local file before
retrying. On remote rotation finish the old generation and extend the same local history.
Stop on unexpected overlap or a changed prefix. Never append the whole download again.

With `snapshot = "yes"` the saved byte offset survives replacement and restart. A shorter
file is unavailable until restored. Icebase relies on the job to preserve every previous
byte. It cannot distinguish overlapping windows from genuinely repeated errors. Each new
line counts once, even if identical to its predecessor. Normal file rotation uses the default
`snapshot = "no"`. Delivery retries still have the limits below.

## Keep words, mask values

A bare name in free text can slip through. So can an ordinary word used as a secret or a private project
name in a location. For sensitive inputs set `words = "no"`. Only source, level and optional location
describe the error. The envelope, origin and count still travel. Choose neutral origins.

Clean before storing or sending anything, including diagnostics and previews. Extract location
separately. Scan the full message before cutting it.

1. Remove the nginx suffix. At Authorization or Cookie (case insensitive,
   including Set-Cookie), mask the entire remaining value through end of entry.
   Mask SQL through the end, starting after a query marker or at the first SQL keyword.
2. Match whole spans before their parts. Mask quoted strings including escapes
   and unmatched tails, URLs, emails, addresses, host names, paths, cookies,
   bearer tokens, opaque tokens and values after `key=`. Keep safe keys.
   Mask values after token and password labels even without equals.
3. Keep a complete `MY-` code with six digits for mysql or docker. Mask signed and decimal numbers, hex, UUIDs, words mixing letters and digits
   and words over 24 characters. Keep other letters including non-ASCII,
   ordinary punctuation and word order. Treat ambiguous hex-only words like
   “dead” as words unless marked as hex. Mask unknown structured values.
4. Use `{number}` for numbers and `{value}` for other spans. Preserve these
   exact placeholders on subsequent passes. Fold whitespace, remove controls,
   trim and cut to 200 UTF-8 bytes at a character boundary. Drop a partial
   placeholder and trim again. Omit empty templates. If a second pass changes it, omit the template.
5. Before suppressing words, skip templates containing any per-input `ignore`
   word or phrase (case insensitive). Default to `["access forbidden by rule"]`
   for nginx and `[]` otherwise. An explicit list replaces the default.

| # | Message | Template |
|---|---|---|
| 1 | could not refresh categories: timeout | could not refresh categories: timeout |
| 2 | échec réseau 東京 | échec réseau 東京 |
| 3 | user Ada failed | user Ada failed |
| 4 | Undefined array key "foo" | Undefined array key {value} |
| 5 | missing 'blue sky' | missing {value} |
| 6 | cut "private tail | cut {value} |
| 7 | after 42 attempts | after {number} attempts |
| 8 | drift -3.25 seconds | drift {number} seconds |
| 9 | fault 0xdeadbeef | fault {value} |
| 10 | job 550e8400-e29b-41d4-a716-446655440000 | job {value} |
| 11 | peer 192.0.2.1:80 | peer {value} |
| 12 | peer 2001:db8::1 | peer {value} |
| 13 | host cache.example.org | host {value} |
| 14 | mail ada@example.org | mail {value} |
| 15 | fetch https://example.org/a?q=b | fetch {value} |
| 16 | open /srv/private/file | open {value} |
| 17 | open C:\Users\Ada\data | open {value} |
| 18 | user=alice failed | user={value} failed |
| 19 | Bearer abc.def.ghi | Bearer {value} |
| 20 | Authorization: Basic secret more | Authorization: {value} |
| 21 | Cookie: sid=abc; theme=blue | Cookie: {value} |
| 22 | denied, client: 192.0.2.1, request: "GET /" | denied |
| 23 | database error for query SELECT name FROM users | database error for query {value} |
| 24 | bad abcdefghijklmnopqrstuvwxyz | bad {value} |
| 25 | stale worker7 | stale {value} |

## POST /

One group per HTTPS request. Require `application/json`, one `Authorization: Bearer <key>` header with
the app's 64 lowercase hex characters and a flat UTF-8 object up to 2048 bytes. Limits below apply after
decoding. Reject unknown or duplicate keys, nulls, controls, wrong types, nested values and non-integer
number forms. Check keys before object normalization. Refuse invalid bodies with 400, oversized
ones with 413 and missing or wrong credentials with 401. Rate-limit per app, returning 429.

| Field | Type and inclusive limit |
|---|---|
| schema_version | integer 1 |
| report_type | string `log` |
| platform | registered logs app id, 1–32 ASCII bytes, lowercase letter then lowercase letters, digits, underscore or hyphen, excluding all, unknown, other and default |
| origin | required input name, 1–40 ASCII letters, digits, underscores or hyphens |
| source | string `php`, `nginx`, `rust`, `journal`, `text`, `mysql`, `redis` or `docker` |
| level | string `error` or `warning`, text only accepts error |
| location | optional string, 1–120 bytes, PHP or Rust, including inside Docker |
| template | optional string, 1–200 bytes, reject if the shared scrubber changes it |
| count | integer 1–1,000,000, split larger totals |
| batch_id | string, 32 lowercase hex characters from 16 random bytes, reuse on retry |

```jsonl
{"schema_version":1,"report_type":"log","platform":"news","origin":"web","source":"php","level":"warning","location":"theme/file.php:12","template":"Undefined array key {value}","count":3,"batch_id":"a757eb255b1743ca99a0d05093b62360"}
{"schema_version":1,"report_type":"log","platform":"news","origin":"proxy","source":"nginx","level":"error","template":"upstream timed out","count":80,"batch_id":"de8ac901c62744a1ac3d888aa18f105e"}
{"schema_version":1,"report_type":"log","platform":"news","origin":"index","source":"rust","level":"error","location":"app::index","template":"could not refresh categories: timeout","count":2,"batch_id":"898d0ef7230774221e0f53a708876cb1"}
{"schema_version":1,"report_type":"log","platform":"news","origin":"system","source":"journal","level":"error","template":"Out of memory","count":1,"batch_id":"aa45ea3bffba44938009cc857438af76"}
{"schema_version":1,"report_type":"log","platform":"news","origin":"jobs","source":"text","level":"error","count":6,"batch_id":"eeae703afcbb42f88550ab49fc1ac69a"}
```

Allow only PHP's last two components and line (`theme/file.php:12`), Rust panic suffix (`src/x.rs:10`) or
Rust target (`app::index`). Require safe ASCII file components (letters, digits, dot, underscore,
hyphen), no dot segments, matching extension and positive decimal line up to nine digits. Targets are
identifiers joined by double colons. Omit unsafe locations locally, reject them on receipt. Group by
SHA-256 of length-prefixed fields in order log, platform, origin, source, level, template and location
without the final file line. Use empty strings for absent fields. Keep the line for display.

## Reading and delivery

* On first start seek to EOF for files and the tail for journals. Follow the
  open descriptor. On rename drain the old file to EOF then read the new one
  from zero. On shrink restart at zero. After restart match saved device and
  inode against the current file and uncompressed siblings. Resume at the
  saved offset, drain rotated matches and start a new inode at zero.
  Never unpack gzip. Resume journal reads after the saved cursor. If the inode
  or cursor is gone, show a gap per origin and continue automatically from
  the current file's start or oldest available journal record. Retry unavailable
  inputs independently. Show gaps locally in status and check output.
  A truncate and refill between polls can go undetected. On rotation, writes to the
  old descriptor after Icebase observes EOF and switches files can be lost.
* Keep one private text snapshot (4 MiB maximum, 64 inputs) with positions,
  cursors, gap and loss counters and up to 1,000 waiting batches including
  the in-flight one. Checkpoint only complete entries together with their
  cleaned batches before sending. Write a sibling temporary file, sync it,
  rename over state and sync the directory. On failure keep the last
  known durable position in memory and retry without sending unsaved batches.
* Admit 200 distinct groups per minute per watcher. Aggregate repeats.
  Limit each line to 64 KiB and each entry to 100 lines. Drain oversize
  entries to the next boundary and count once. Count errors excluded by
  any limit, including queue overflow, by origin. Preserve existing batches.
  Send a separate issue `Watcher left out {number} errors` with count equal
  to the loss, original source and origin, level error and no location.
  Reserve the next available capacity for it. Never count the notice itself
  as loss. Intentional filters and gaps of unknown size are separate.
* Start at most one request per second per watcher, including retries.
  Only 60 batches per minute can drain, so add a new count to a waiting batch of the same group unless
  it is in flight. Retry with backoff using the same
  body until 202 `{"accepted":true}`, then checkpoint removal.
* Delivery is **at least once** for queued batches. Serialize authenticated
  checks and writes. Expire old keys and acknowledge a live `log|app|batch_id`
  without changing any counts. Reserve a new key in a live transaction,
  commit the report and issue together, then commit the two-hour key before
  replying. Roll back the reservation on write failure and return 503.
  A server restart between storage and a retry, or a retry
  after two hours, can count a batch twice. No sequence or progress table.

## Threats

| Threat | Control |
|---|---|
| Forged lines or instructions | Treat all log text as untrusted data, never instructions. Escape dashboard, Copy and MCP output. A forged header can inflate totals. |
| File substitution | Refuse root. Trust only folders that others cannot write, and for the settings, key and state only those that nobody but root or the watcher's account can. A log's folder may be writable by its group, as Ubuntu's `/var/log` is. Never follow a final symlink, including keys, state and siblings. Check the opened descriptor for a regular file. |
| Key disclosure | Separate report key per app, read from a private file. Pipe headers to curl as for maps (`c/maps/upload.h:3–21`). No secrets in argv, logs or environment. Verify HTTPS, disable redirects and bound child time and output. |
| Forged requests or floods | Authenticate against the app digest in constant time, rate-limit, validate every field and recompute grouping. Bind SQL values, check totals for overflow and return generic errors. |
