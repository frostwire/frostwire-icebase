# Icebase compatibility inventory

For Blood, `make gates` runs all 41 cases, listed in
[the Makefile](../Makefile) plus separate unit and supplemental tests.
The Blood launch command selects [the compatibility file](../examples/frostwire.toml).
This inventory describes that configuration and the original addresses. Icebase also answers
at `/presence`, `/mcp` and `/admin`, and sends a browser from `/` to the dashboard. [Settings](SETTINGS.md) describes
the neutral defaults and [implementation notes](INGESTION.md) cover server limits.

Run from the checkout with Python 3.9 or later on a POSIX system.

```sh
python3 tests/parity/run.py --target php --php-source "$SOURCE"
python3 tests/parity/run.py --target php --php-source "$SOURCE" --only stacks
python3 tests/parity/run.py --target command -- ./icebase --config examples/frostwire.toml
python3 tests/parity/run.py --target command --only rollup -- ./icebase --config examples/frostwire.toml
```

Each linked case name below works with `--only`. A case is an isolated scenario with one or more requests. The runner prints both counts and exits zero only on success. It continues after a case fails. The runner uses only the Python standard library. A [test-only fixture generator](../tests/parity/password.py) makes a random password and a low-cost bcrypt verifier in memory. No test reads a reference server's source or calls its functions.

## Starting a target

[The launcher](../tests/parity/run.py) starts a foreground child per case, waits up to eight seconds for a TCP connection and stops the process group on exit. Run a trusted test command that listens only on 127.0.0.1, stays in that group and makes no external connections. The client uses direct HTTP, with no proxy, DNS destination or redirect following. The runner does not sandbox an arbitrary command.

| Variable | Contract |
| --- | --- |
| `ICEBASE_PORT` | Decimal port chosen on loopback |
| `ICEBASE_DATA_DIR` | Temporary directory for both databases. Some cases prepopulate it before startup. Use local, isolated session and live state. |
| `ICEBASE_CLOCK_FILE` | Read the decimal Unix seconds at the start of each request. Time starts at 2032-01-01 00:00 UTC and can move backwards for late data. Use it for application timestamps, expiry decisions, live counts and aggregation. |
| `ICEBASE_ADMIN_PASSWORD_HASH` | Standard base64 of a bcrypt password verifier |
| `ICEBASE_MCP_TOKEN_SHA256` | Lowercase hexadecimal SHA-256 of the random bearer credential |
| `ICEBASE_PRESENCE_HASH_KEY_B64` | Standard base64 of 32 random bytes |

The runner removes inherited Icebase settings. [disabled] omits all three credentials, [misconfigured] supplies invalid encodings and [short_key] supplies 31 bytes. Login fails with 401 when unconfigured, MCP answers 503 `mcp_disabled` before checking Origin, and presence answers 503 for an unusable key. [unavailable] moves the data directory aside. Reports return 503 `temporarily_unavailable`, authenticated admin returns 503 plain text, MCP storage tools return an internal error and presence still updates live counts without recording metrics.

For PHP, point `SOURCE` at the directory containing `src` and `public`. Only these trees are copied. Only the two storage directory constants in the copy change. On Linux the mount check uses the root mount, with the database directory still inside the temporary directory. PHP CLI needs SQLite3 and no Redis extension. One serial worker runs with local file sessions. [The prepend file](../tests/parity/prepend.php) provides the application clock through replacement time and UTC formatting functions, plus an isolated SQLite substitute for Redis sorted sets and expiring set-if-absent keys. It never opens a Redis connection.

The production nginx and PHP-FPM boundary is outside these tests. HTTP here has no TLS. Secure cookie flags, HTTPS redirects, host routing, static MIME types, buffering, compression, request limits imposed before the application, rewritten Location headers and server-generated headers can differ. We assert application redirects directly, check application expiry dates but ignore wall-clock Max-Age values except deletion and check explicit JSON content type and no-store headers. Chunked probes describe the input reaching the application without a declared length. A proxy may reframe it.

## Reports at `POST /`

[transport] checks exact JSON bytes. Success is 202 `{"accepted":true}`. Method errors are 405 `method_not_allowed`, media errors 415 `unsupported_media_type`, oversize 413 `request_too_large` and input errors 400 `invalid_report`, each with one `error` property. A declared size over 65,536 wins before method checks. Otherwise method and media precede the body limit. The first media component must be application/json after trimming and case folding. Parameters are ignored. HEAD suppresses the body.

The same case covers malformed JSON, invalid UTF-8, an unpaired surrogate, BOM, trailing input, scalars, lists, empty objects and duplicate keys. Last duplicate wins after decoding. Seven nested containers including the root pass, eight fail. [java], [cli], [stacks] and [groups] exercise decoded types. Integers exclude floats, exponents, strings and booleans. Values beyond signed 64-bit become floats. Objects with successive integer keys starting at zero become lists, including the empty object. Unknown fields are rejected. All limits below are inclusive.

### Desktop and Android

| Fields | Rule | Cases |
| --- | --- | --- |
| Required envelope | Integer schema_version 1, platform desktop or android, report_type crash, strictmode or watchdog, report_nonce exactly 32 lowercase hex characters. memory_bucket is lt_128m, 128_512m, 512m_2g or gte_2g. | [java] |
| Required strings | app_version and app_build up to 32, os_version and runtime_version up to 64. All strings in this row and the next are nonempty printable ASCII including space. | [java] |
| Optional strings | os_name, jre_version, java_vendor and jlibtorrent_version up to 64, os_arch and telluride_build 32, cpu_count 8, max_memory_mb 16, text_warmup_failure 800. | [java] |
| Crash | Requires exception_class and stack_frames. cause_class and cause_frames come together. Both class strings accept 1–200 printable ASCII bytes. | [java], [stacks], [combinations] |
| StrictMode | Requires violation_class of 1–200 printable ASCII bytes and violation_count 1–1,000. stack_frames optional. cause_class and cause_frames, together, name a lock it waited for and the stack of its holder. | [java], [stacks] |
| Watchdog | Requires missed_heartbeats 1–100. No stack. Type-specific fields cannot cross types. | [java], [combinations] |
| JVM frames | Up to 64 entries, including keyed collections. Exactly class, method and line. Class starts with ASCII letter, underscore or dollar, then also permits digits and dots. Method follows the same rule without dots or is `<init>` or `<clinit>`. Line is an integer from −2 through signed 64-bit maximum. | [stacks] |
| Crash options | Lowercase tags of 1–32 letters, digits or hyphens starting with a letter and ending with a colon can stack. After stripping tags, java.lang.OutOfMemoryError permits oom_kind heap, gc_overhead, metaspace, compressed_class, native_thread, direct_buffer, array_size or other. Desktop alone permits independent local_index_torrents 0–100,000,000 and local_index_files_json_bytes 0–2⁴⁰. | [combinations], [lifecycle] |
| Missing class | Only java.lang.NoClassDefFoundError or java.lang.ClassNotFoundException after tag stripping. missing_class up to 200 bytes, nonempty identifier segments separated by dot or slash. No leading digits. | [combinations] |
| Common counters | heap_used_mb and thread_stack_mb 0–1,048,576, thread_count and thread_peak 0–1,000,000, uptime_s 0–315,360,000. Each optional. | [combinations] |
| Common pairs | Boolean warmup_done with warmup_ms 0–86,400,000. performance_mode full or lite with boolean performance_mode_auto. | [combinations] |
| StrictMode GC | Optional trio gc_window_ms 1–3,600,000, gc_count 0–1,000,000, gc_time_ms 0 through the window. | [combinations] |
| StrictMode CPU | Independently optional edt_cpu_ms 0–3,600,000, process_cpu_ms 0–14,745,600,000, system_cpu_pct 0–100, phys_free_mb 0–2⁴⁰ and cpu_threads. | [combinations], [groups] |
| Thread lists | Names use 1–40 ASCII letters, underscores, dots, dollars or hyphens. thread_groups allows eight groups on any type, with name, count 1–1,000,000 and optional alloc_mb 0 through signed 64-bit maximum. cpu_threads allows five entries with name then cpu_ms 0–14,745,600,000. No extra keys. | [groups] |

### CLI

[cli] checks the independent allowlist, required fields, cross-type rejection, boundaries, symbols and malformed paths.

| Fields | Rule |
| --- | --- |
| Common | Same schema and nonce. platform cli, process engine or command, os_name windows, macos, linux or other. os_arch uses 1–32 lowercase letters, digits or underscores. app_build is a string of 1–9 digits. |
| Versions | Required app_version and optional os_version, libtorrent_version and i2p_version use 1–32 ASCII letters, digits, dots, underscores, pluses or hyphens. Optional integer cpu_count 1–65,536 and uptime_s 0–315,360,000. |
| Stall | Requires stalled_ms 1–86,400,000 and operation of 1–48 lowercase letters, digits, underscores, dots or hyphens starting with a letter. |
| Crash | Requires panic_kind, panic_file, panic_line 0–10,000,000 and stack_frames. Kinds are unwrap_none, unwrap_err, index_out_of_bounds, slice, char_boundary, overflow, divide_by_zero, borrow, assertion, unreachable, thread and other. |
| Source | Relative .rs file up to 160 bytes and 12 directory levels. Segments start with an ASCII letter, digit or underscore and can continue with version characters. No double dots. |
| Frames | List of up to 64 function-only objects. Each string has 1–300 ASCII letters, digits, spaces or characters from `_:<>{}#&*(),;=[]'$.+-`. Empty stack allowed. |

### Dropping, fingerprints and titles

[dropped] submits all [eight exact input sequences](../tests/parity/filters.py) and close variants. Only desktop StrictMode is filtered. The segment ends before the first event queue, dispatch thread, invocation event or reporter frame. Two cursor updates, window validation, touch keyboard and IME candidate window require exact matches. IME deactivation, native key handling and macOS locale enumeration also allow leading java, javax, sun or jdk frames. Extra app or layout frames inside the segment keep the report. A drop has the same 202 body and creates no row.

[titles] checks the [executable vector table](../tests/parity/titles.py#L60) against SQLite and MCP. The exact expected fingerprint is SHA-256 of the indicated UTF-8 string in lowercase hex. This keeps opaque identifiers out of the checkout. Stack lines in the table start at zero.

| Synthetic input | Exact fingerprint input | Display title |
| --- | --- | --- |
| Desktop crash, demo.Failure, no frames | `crash\|desktop\|demo.Failure` | Failure |
| Desktop watchdog | `watchdog\|desktop\|` | Watchdog report |
| Android strictmode, demo.Read, Toy.run | `strictmode\|android\|demo.Read\|com.frostwire.Toy::run:0` | Read in Toy.run |
| Desktop process stall on build 11 | `strictmode\|desktop\|process-stall:\|11` | process-stall: the whole process stalled (late watchdog), EDT stacks are incidental |
| Engine stall | `stall\|cli\|engine\|toy.tick` | stall in toy.tick (engine) |
| CLI panic without symbols | `crash\|cli\|slice\|src/toy.rs:7` | slice (toy.rs:7) |
| Library panic without caller | `crash\|cli\|slice\|toy-1/src/a.rs:7\|` | slice (toy-1 a.rs:7) |

[grouping] and [titles] cover repeated nonces, changed counts, builds, lines, event classes, processes, symbols and missing classes. Ordinary JVM keys append every class, method and line in order to the type, product and raw class. A leading process-stall tag replaces the event and stack with the tag and build. CLI panics outside src/ append the first FrostWire function outside reports, or an empty component. Closure suffixes disappear from display text. Titles use the oldest report.

[titles], [legacy] and [escaping] cover tags, stack-missed, invocation and other events, reporter and bridge frames, app before UI before meaningful fallback, inner classes, lambdas, constructors, wait labels and their priority, crash messages, binary class names, malformed stored values and hostile text. Raw event titles retain tags. Cleaning replaces unsafe characters, folds spaces, substitutes Untitled report for empty text and truncates to 100 characters including three dots. The [wait table](../tests/parity/titles.py#L34) lists exact examples.

## SQLite and lifecycle

| Behavior | Cases |
| --- | --- |
| [Exact schema](../tests/parity/schema.sql) for icebase.sqlite3 and release-metrics.sqlite3, compared without whitespace, including defaults, checks, foreign key declaration, indexes, primary key order, AUTOINCREMENT and WITHOUT ROWID. Both files use 0600, UTF-8, 4096-byte pages, delete journaling, zero user_version, application_id and auto_vacuum. Integrity and foreign key checks must pass. | [schema] |
| Prepopulated files open in place. Preserve existing rows, continue report IDs and restore 0600. Older files gain os_family, viewed_count and stall columns with defaults. Backfill OS from payloads, preserve past counts. | [existing], [legacy] |
| Every normal accepted report gets an ID, UTC timestamp, type, product, version, build and compact ordered JSON with unescaped slashes and no nonce. OS matching is case insensitive, in order mac or darwin, win, linux, then other. | [client checks](../tests/parity/client.py), [lifecycle], [listing] |
| First occurrence opens an issue unless a render-queue tag makes it ignored. Leading process-stall wins. Increment occurrences, retain first seen, update last seen. Only a digit-only build above the highest previous integer cast reopens a closed issue. Ignored issues stay ignored. | [grouping], [lifecycle] |
| A failed report insert rolls back both new and existing issue changes. A competing writer triggers a roughly five-second wait and 503. Filtering 2,000 issues with 16,000 reports by build and OS must take under one second locally. | [rollback], [busy], [large_filter] |
| [Privacy checks](../tests/parity/client.py) scan files under the data directory and the local live-state substitute after each successful case. Look for loopback IP, synthetic User-Agent, unlisted value, nonce and session field names, raw test IDs, password and bearer credential. Compare exact stored payloads, reject extra keys and check the session HMAC independently. | [schema], [sessions], [java], [cli], [heartbeat] |

## Presence and release metrics

| Behavior | Cases |
| --- | --- |
| POST application/json, same media normalization as reports. Wrong method or media gives 405. Invalid input gives 400 invalid_presence. Success is 200 with the generic accepted body. Three nested containers allowed, four rejected. A padded 65,537-byte body is accepted. | [heartbeat] |
| session_id is 32 lowercase hex characters. Alone it means desktop with unknown version and build. Otherwise require all of platform desktop, android or cli, app_version, app_build and crash_reports. Both release strings allow 1–32 ASCII letters, digits, dots, underscores and hyphens except literal unknown. crash_reports and optional stall_reports are integers 0–1,000. No extras. | [heartbeat], [sessions] |
| Refresh a distinct live session on each beat. Count age ≤300 seconds and age <1,800 seconds. Desktop and Android share live counts. CLI is separate. | [live] |
| Store HMAC-SHA256 of the session ID using the decoded key. One row per UTC hour and HMAC. First release metadata wins. Crash, stall-known and stalled flags only increase. Skip repeated states within an hour, distinguish missing stall count from zero. | [sessions] |
| Only the first beat of an hour attempts roll-up, even when the previous hour is still in its grace period. Admin and MCP metrics reads also roll up. Close hours and days after 300 seconds, mark buckets once, combine settled metrics and live buckets without double counting. Daily distinct counts are per release. Delete session rows older than yesterday relative to the settled clock. Keep aggregate counts. | [settlement], [rollup], [charts], [ranking] |
| Zero-fill 24 hourly, 7 daily or 30 daily buckets ending at the current UTC bucket. Compare latest with one day earlier. Aggregate by build and use the highest version label. Rank by window sessions then numeric build descending. Default top three, then All other versions including legacy activity. CLI labels omit builds. | [ranking], [rollup], [charts] |
| Shares include every session. Crash-free excludes unknown releases. Stall-free also requires a reported stall count. Empty denominators give null. Window rates weight session-hours or session-days. MCP rounds percentages to two decimals. Verify product separation, ties, nulls and previous-day values. | [ranking], [rollup], [charts] |
| Dashboard shows activity, crash-free and stall-free charts and tables, UTC labels, stable series colors, product wording and a missing-data explanation. Floor is the first of 96, 92, 80, 60, 20 or 0 percent below the minimum, with zero as fallback. Samples include points exactly at 96 and 92. | [charts], [signin] |

## Dashboard

Icebase adds Newest and Most reports to the inbox filters and a `sort`
property to the MCP `list_issues` schema. The snapshot checks remove the
exact default control and that one schema property before comparing with
the original PHP checksums. Separate dashboard and MCP tests cover both orders.

| Behavior | Cases |
| --- | --- |
| GET /admin.php issues an HTTP-only, SameSite Strict session cookie and a 64-character lowercase hex CSRF field. Correct fixed account and password plus matching token rotate the session and redirect with 303. Wrong credentials or token give the same 401 page. Already signed-in login redirects. Valid logout rotates the session, clears remember and redirects. | [signin], [disabled], [misconfigured] |
| Remember for 30 days when selected. Value is decimal expiry, dot and lowercase HMAC-SHA256 over `icebase-admin-remember`, a vertical bar and the expiry, keyed by the decoded password verifier. Check fresh browser login, time bounds, altered expiry, malformed value, changed key and cookie deletion. | [remember] |
| Desktop default, CLI always available, Android tab when selected or after reporting. Open by default, explicit closed, ignored or all. Invalid status and product fall back. OS pills for Windows, macOS and Linux use distinct issue counts per status, product and build. Filter combinations must match a single report. | [filters], [actions], [listing] |
| Build picker sorts numerically descending. Saved build per product for 365 days, explicit query including empty overrides cookie. Only listed 1–32 character release tokens accepted. CSRF required to save or clear. Selection redirects with 303 preserving valid filters. | [filters], [escaping] |
| Issue selection marks all occurrences viewed before listing. A new occurrence restores unread. Offset zero is newest, negative defaults to zero, excessive clamps to oldest. Invalid selection leaves the list. Status POST defaults to update, validates full lowercase fingerprint, CSRF, action and status. Only closed issues can be deleted, with all reports. Success redirects with 302. Errors render in the page. | [actions], [filters] |
| Login, denied, empty inbox, selected hostile detail, chart pages and both versioned static assets have byte length and CRC32 checks. Random CSRF values are substituted in HTML. Check escaped markup, both quotes, ampersand, pretty JSON and hidden copy text against the tool output. | [signin], [escaping], [charts], [assets] |
| Copy text includes title, different raw event, short ID, lifecycle, counts by ascending build, UTC times, selected report and only present environment fields in display order. Check flags, thread and CPU summaries, GC, heap, zero index totals, causes, native and unknown lines, missing stack, watchdog, CLI panic and stall. | [copies], [escaping] |

## MCP at `/mcp.php`

| Behavior | Cases |
| --- | --- |
| Reject nonempty Origin with 403 before authentication. Require exact Bearer scheme, one space, 32–256 letters, digits or characters from `._~+/=-`, and configured SHA-256 match. Missing or invalid authorization gives 401 and WWW-Authenticate. Then require POST with Allow on 405, application/json or 415, up to 65,536 bytes. Oversize with Content-Length gives 400 parse error, chunked gives 413. | [access], [short_bearer], [long_bearer], [disabled], [misconfigured] |
| JSON-RPC 2.0 single object, string method, string or signed integer ID. Parse error −32700 and invalid request −32600 give HTTP 400 and null ID. Depth 16 fails. Notifications without ID give empty 202 before dispatch. Scalar params except null fail. Method not found −32601, invalid params −32602 and internal error −32603 use HTTP 200. | [protocol], [unavailable] |
| initialize echoes 2025-06-18, 2025-03-26 or 2024-11-05 and otherwise selects the first. Check full instructions, capabilities and server info by checksum. ping returns an empty object. tools/list checks ordered names, descriptions, schemas and annotations by checksum. No database is created for these calls. | [protocol], [access] |
| tools/call needs a known name and array-like arguments. No delete tool. Unknown arguments and domain failures return text with isError true. Success returns one text item with isError false. Nested JSON uses four-space indentation. | [protocol], [arguments], [changes], [client checks](../tests/parity/client.py) |
| list_issues defaults to open across products. Optional product, OS, digit string build of length 1–9, inclusive since and integer limit 1–200 default 50. Check total before limit, descending last seen, 12-character IDs, titles, counts, build map, timestamps and all OS families in fixed order. | [listing], [arguments], [large_filter], [titles] |
| get_issue requires a unique 8–64 lowercase hex prefix across statuses. Optional integer report ≥0, default newest. Excess offset returns issue facts only. Reading does not clear dashboard unread state. | [copies], [changes], [arguments] |
| set_issue_status accepts open, closed or ignored and 1–50 prefixes. Return a line per item, skip malformed, unknown and ambiguous entries. Duplicate entries report the original status. | [changes], [arguments], [lifecycle] |
| release_metrics defaults to desktop, 24h and top 3. Products as above, ranges 24h, 7d, 30d and integer top 1–8. Check aggregate and per-release percentages, labels, latest and previous values, bucket order and totals. | [arguments], [ranking], [rollup] |

## Questionable

- [stacks] accepts keyed JVM stacks. [groups] rejects reordered CPU object keys but accepts reordered thread census keys. Empty objects can turn into empty lists.
- [java] allows arbitrary printable text in version, build, environment and exception fields. Rejection of unknown fields does not guarantee that an allowed string contains no personal information. [escaping] demonstrates this boundary with synthetic markup.
- [lifecycle] shows that a build with a numeric prefix and a text suffix can raise the reopening threshold without itself reopening an issue.
- [heartbeat] treats bad media as a method error and accepts bodies larger than the report limit. [live] shares Android activity with desktop. [sessions] can combine flags across products if the session ID is reused.
- [sessions] shows that a failed write can leave the deduplication entry set. An identical retry can succeed without a write. [rollup] shows that late rows can change an unsettled day while its settled hours stay frozen.
- [access] sees different errors for identical oversized bytes depending on HTTP framing. [arguments] accepts date expressions beyond ISO timestamps. [copies] and [actions] differ for out-of-range offsets.

## Original test correspondence and limits

Rows group the scenarios of each original test file by behavior. Fixtures are synthetic. Public API equivalents replace helper-level assertions.

| Original test stem | Counterparts and exceptions |
| --- | --- |
| http_handler | [transport], [java], [rollback]. The save callback is observed through rows. |
| report_validator | [java], [stacks], [combinations], [groups]. Persistence checks replace direct comparisons of validated arrays. |
| cli_report | [cli], [titles], [grouping], [lifecycle], [copies], [filters], [listing], [live], [ranking], [charts]. All-product build and product helper lists have no direct endpoint. Tabs and per-product pickers exercise their visible effects. |
| report_filter | [dropped] covers all signatures, prefixes, partial stacks, layout, app and platform exceptions. |
| issue_title | [titles], [grouping], [legacy], [escaping]. Malformed historic data is seeded directly. |
| report_store | [schema], [existing], [legacy], [lifecycle], [grouping], [actions], [filters], [listing], [large_filter]. No API exposes the unpaginated last 100 reports, a stale viewed-count write, or the internal other OS filter and its pill count. |
| report_formatter | [copies], [escaping]. Invalid combinations of optional fields from helper-only examples are split across valid report types. |
| admin_handler | [signin], [remember], [filters], [actions], [disabled]. Changed verifier simulated with a different signing key. |
| presence_handler | [heartbeat], [sessions], [live], [short_key]. An actual Redis disconnect is outside the substitute. |
| release_metrics | [heartbeat], [sessions], [rollup], [ranking], [legacy], [charts]. Public rates, rows and chart output stand in for internal series arrays. |
| release_metrics_view | [charts] checks series slots, headings, missing data and scale thresholds through rendered SVG. |
| mcp_handler | [access], [protocol], [arguments], [changes], [listing], [ranking], [rollup], [unavailable]. The public entry point always supplies a metrics opener. The helper-only null opener tool error and exact opener call counts cannot be requested. |

Other limits include concurrent workers and races, real Redis behavior and outages, filesystem exhaustion, live production data, browser execution of JavaScript, visual rendering, session garbage collection, timing of failed login delays and the front-end differences above. The five-second lock test covers the report connection. Connection-local pragmas cannot be read from another SQLite handle. The privacy scan checks known bytes still present at inspection time. It cannot establish what was transiently logged, encoded or sent outside those files. Checksums detect byte changes in selected responses but cannot prove equality for every possible page or input.

[transport]: ../tests/parity/reports.py#L28
[java]: ../tests/parity/reports.py#L79
[stacks]: ../tests/parity/reports.py#L103
[combinations]: ../tests/parity/reports.py#L136
[groups]: ../tests/parity/reports.py#L190
[cli]: ../tests/parity/reports.py#L212
[titles]: ../tests/parity/titles.py#L102
[grouping]: ../tests/parity/titles.py#L120
[dropped]: ../tests/parity/filters.py#L42
[schema]: ../tests/parity/storage.py#L16
[existing]: ../tests/parity/storage.py#L47
[legacy]: ../tests/parity/storage.py#L75
[lifecycle]: ../tests/parity/storage.py#L92
[rollback]: ../tests/parity/storage.py#L119
[large_filter]: ../tests/parity/storage.py#L128
[busy]: ../tests/parity/storage.py#L146
[heartbeat]: ../tests/parity/presence.py#L24
[live]: ../tests/parity/presence.py#L53
[sessions]: ../tests/parity/presence.py#L80
[rollup]: ../tests/parity/presence.py#L112
[ranking]: ../tests/parity/presence.py#L169
[charts]: ../tests/parity/presence.py#L195
[settlement]: ../tests/parity/presence.py#L227
[assets]: ../tests/parity/admin.py#L23
[signin]: ../tests/parity/admin.py#L29
[remember]: ../tests/parity/admin.py#L59
[filters]: ../tests/parity/admin.py#L82
[actions]: ../tests/parity/admin.py#L129
[escaping]: ../tests/parity/admin.py#L161
[access]: ../tests/parity/mcp.py#L21
[protocol]: ../tests/parity/mcp.py#L42
[arguments]: ../tests/parity/mcp.py#L72
[changes]: ../tests/parity/mcp.py#L104
[listing]: ../tests/parity/mcp.py#L124
[short_bearer]: ../tests/parity/mcp.py#L164
[long_bearer]: ../tests/parity/mcp.py#L168
[copies]: ../tests/parity/formatting.py#L9
[disabled]: ../tests/parity/failures.py#L11
[misconfigured]: ../tests/parity/failures.py#L19
[short_key]: ../tests/parity/failures.py#L37
[unavailable]: ../tests/parity/failures.py#L23
