# Local error logs

Linux proposal. A background `icebase watch` reads logs beside their writers. Run one in the container
for PHP and nginx and another on the host for Rust and cron. Both can report to one Icebase app. Give
each input a distinct, stable `origin`. Nothing runs in the page request.

## Setup

With Icebase installed and the receiver behind HTTPS, use these five commands. Run the first two on the
receiver. The proposed registration command adds a `logs` app, keeps a SHA-256 digest and creates a private file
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

MySQL comes later. The first database is managed and has no local log. When a feed exists, parse its
timestamp, thread, severity and subsystem, remove SQL and test against synthetic examples before adding a
wire source.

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
3. Mask signed and decimal numbers, hex, UUIDs, words mixing letters and digits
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
| source | string `php`, `nginx`, `rust`, `journal` or `text` |
| level | string `error` or `warning`, text only accepts error |
| location | optional string, 1–120 bytes, PHP or Rust only |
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
  inputs independently. Show gaps locally in status and check output. A truncate and refill between polls can go undetected.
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

## Four implementation pieces

Proposed pure Blood interfaces. LogStep returns a clean frame, optional event and loss. LogCount splits kept and lost amounts.

```blood
fn log_scrub(message: str) -> str
fn log_decode(raw: [u8]) -> Option<LogBatch>
fn log_group(batch: LogBatch) -> str
fn log_line(source: str, line: [u8]) -> LogLine
fn log_step(frame: LogFrame, line: LogLine, idle: bool) -> LogStep
fn log_resume(saved: LogPosition, seen: LogIdentity) -> LogDecision
fn log_add(current: i64, delta: i64) -> LogCount
```

Paths below are relative to `src/` except tests and docs. Each piece owns its files.

1. **Contract and masking** — add `logs/contract.blood`, `logs/scrub.blood` and `logs/codec.blood`.
   Add logs and digest settings at `settings_rules.blood:26–28,43,64` and `settings_file.blood:4`.
   Update the privacy exception at `docs/DESIGN.md:19–21` when shipping.
   **Done** when `tests/log_contract.blood` round-trips all five bodies, checks all 25 vectors,
   UTF-8 cuts, idempotence, duplicate keys, invalid locations and grouping across line changes.
2. **Parsing** — add `watch/lines.blood`, `watch/frames.blood` and `watch/journal.blood`.
   **Done** when `tests/log_parse.blood` splits each fixture at every byte, counts a PHP stack,
   Rust panic or traceback once, tests ignore and words settings and fuzzes malformed input
   without traps or marked secrets in frames. Every output must pass piece 1.
3. **Watcher and setup** — add `watch/command.blood`, `watch/files.blood`, `watch/state.blood`
   and `watch/send.blood`. Dispatch both commands before setup locking at `commands.blood:99–115`
   with Host from `main.blood:130–138`. Use Blood 0.0.25 `std.sys.Fs` stat_fd, read_at, sync
   and rename, ReadNonBlockNoFollow for inputs and spawn_io for curl and journalctl.
   Document both helpers in `DEPENDENCIES.md` and the feature in `changelog.txt` under UNRELEASED.
   **Done** when `tests/watch.py` proves check mode is inert and exercises rotation, shrink,
   gzip gaps, cursor loss, symlinks, crashes around rename and reply, TLS failure and all limits.
4. **Receiver and views** — add `ingest/log_reports.blood`, `store/log_save.blood` and `dashboard/log_detail.blood`.
   At `main.blood:39–50` require log type and logs app together. Reject probes and log presence
   including implicit defaults at `ingest/presence.blood:3–7`. Reuse LIVE recent
   (`store/schema.blood:90–102`, `ingest/metrics.blood:40–44`) with rollback on failure.
   Replace the unit increment in `ingest/issues.blood:78–81` only for logs. Store one validated
   payload without batch id, using unknown, 0 and linux for version, build and OS
   (`store/schema.blood:12–22`). Weight expiry and recount at `store/settings_store.blood:96–107`.
   Show and filter origin, source and level at `store/issue_queries.blood:3–5,29–43`,
   `dashboard/dashboard.blood:112–127`, `catalog.blood:21–28` and `mcp/tools.blood:50–69`.
   Show template, location and count at `ingest/titles.blood:100`, `dashboard/detail.blood:43–55`,
   `mcp/tool_output.blood:49–57` and `mcp/report_copy.blood:119–135`. Page by batches.
   **Done** when `tests/log_ingest.py` covers auth, re-scrubbing, rollback, retries and restart,
   `tests/log_views.py` shows 80 + 3 as two pages, 83 occurrences and 3 after expiry,
   and `make gates` passes with unchanged parity tests.
