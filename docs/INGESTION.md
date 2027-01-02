# Reports, presence, MCP and dashboard

Run `make gates` to check, test, build and run parity. Start the release
binary with `./icebase` or `./icebase serve`. See the [settings manual](SETTINGS.md)
for `/etc/icebase/icebase.toml` and the `--config FILE` override. Run
`./icebase check-config` with the same override before restarting.
The listener stays on loopback. Set `ICEBASE_PORT`
(default 8787) and `ICEBASE_DATA_DIR` (default current directory).
The directory must already exist. Use the same persistent, randomly
generated presence key across restarts. See [PARITY.md](PARITY.md) for
the environment variable formats.

The server handles `POST /`, `POST /presence` and `POST /mcp`.
Open `/admin` for the dashboard. The addresses of the original server,
`/presence.php`, `/mcp.php` and `/admin.php`, work the same. Leave
`ICEBASE_CLOCK_FILE` unset outside tests. With the variable set, each
request reads up to 32 bytes of Unix seconds from a regular file.
Missing or invalid values fall back to the wall clock.

The HTTP layer allows 512 open connections and caps bodies at 128 KiB, including presence. It can reject
larger messages before the application formats a JSON error. Reports and MCP
have a separate 64 KiB application limit. The two persistent databases
open lazily. A private in-memory SQLite database holds live counts
and two-hour deduplication keys. Its page budget is 32 MiB. At capacity,
a failed insert returns 503. A restart clears live state.

## Choosing an application

Send the registered id in `platform` on both endpoints. The fallback id is
`app`. Add an id in Settings to use it immediately. Use `product` for
that same id when filtering issues or requesting metrics. The server,
desktop and Android kinds use the [JVM fields](PARITY.md#desktop-and-android).
Native uses the [CLI fields](PARITY.md#cli). The inventory describes the
compatibility configuration. Report version and build grammars, extra fields,
stall filters and labels depend on your file. Server applications also accept the following extension.

### Android reports and maps

For `kind = "android"`, `process_exit` requires the usual JVM envelope,
`reason` and `importance`. Only reason `native` allows `native_frames`.
See the [exact enums, frame limits and grouping rules](DESIGN.md#android-exit-ingestion).
One report counts as one exit. Importance appears across the issue in
dashboard detail and MCP get_issue. ANRs remain strictmode reports.
The 64 KiB report cap still applies.

The optional Android string `r8_map_id` is exactly `r8-map-id-` and
64 hex digits. The JSON view retains the original frames without the
nonce, plus the translated stacks and class names in `_r8`. The stack tab,
copy text, title and MCP use the translation saved at ingestion.

[Map uploads](ANDROID.md#read-minified-stacks) use a separate bearer
credential. The endpoint stays disabled without a valid distinct
`ICEBASE_MAP_TOKEN_SHA256`. The CLI sends `application/octet-stream`
to `POST /private/map` in 120 KiB chunks, with a shorter last chunk if
needed. `X-Map-App` names the app and `X-Map-Offset` gives the decimal
byte offset. Offset zero starts a new upload and discards any partial
one. There is one staging slot. The limit is 128 MiB packed and
512 MiB per SQLite index with 4 KiB pages. Budget disk for each release.
An interrupted server can leave a private `.upload-*` file in the data
directory. Remove stale files only with the server stopped.

HTTP 202 asks for the next chunk, 201 confirms installation, 409 means
a conflicting file or offset. Storage failures return 503. The server rejects requests with Origin,
checks header boundaries, record counts, symbols, ranges, inline depth
and digest, and exposes no map download. Use HTTPS. The CLI also accepts
HTTP at 127.0.0.1 with an explicit port for local testing.

### Server extension

Use the JVM envelope with token releases, numeric OS and runtime versions
(digits and `._+-`, digit first), optional OS family Linux, Windows, macOS
or Other and optional decimal CPU string 1–65,536. Use an array of 1–64
JVM frames with class up to 200 bytes, method up to 160 and integer line
−2 through 2,147,483,647. Process stalls may have an empty stack.
The [kind table](../src/ingest/server_reports.blood) lists required measurements.
Duration is 1–86,400,000 ms, pool size and deadlocked thread counts
1–1,000,000, queued tasks 1–2,147,483,647. Process stalls use the JVM GC
trio. Text extras are excluded. Filter by `kind` in the inbox or MCP
`list_issues`. Stack grouping follows the application's package settings.

A server heartbeat may include `requests`, `failed_requests` and
`stuck_requests` as integer minute deltas from 0 through 1,000,000,000.
Each accepted delta adds to the receiving UTC hour in the optional
`request_hours` table. Missing counters contribute zero. Avoid replaying
beats. Session flag deduplication does not deduplicate these deltas.
The dashboard and MCP `release_metrics` include up to 100 releases by
traffic in the selected window. MCP adds `request_metrics` with counts,
error-free percentage and stuck requests per million. Rates with no
requests are null. Compare treats an absent table as empty.

The original SQLite databases open in place with
`./icebase serve --config examples/frostwire.toml`. No conversion is needed.
Keep the same data directory and presence key. Application registration
controls ingestion. Dashboard credentials and MCP tokens still cover the
whole database, including historical reports.

## Dashboard

Set `ICEBASE_ADMIN_PASSWORD_HASH` to standard base64 of a bcrypt verifier.
Use the account `admin`. The same Openwall code verifies 2a, 2b and 2y on
both platforms. Missing or malformed settings and costs outside 4–12
disable sign-in and remembered access. The worker checks one password
at a time. Across sessions it allows five checks in a rolling four-second
window measured on a monotonic clock. Excess attempts get the usual 401.
This replaces the reference server's random sleep after failures. The limit is
for everyone together, so somebody who keeps guessing can also keep you from
signing in. Limit POSTs to `/admin` and `/admin.php` per address in the proxy.

Terminate HTTPS at the proxy. Set `ICEBASE_SECURE_COOKIES=1` there in the
server environment, or have the proxy overwrite `X-Forwarded-Proto` with
`https`. Preserve Host and forward the browser's Fetch Metadata headers.
Serve the dashboard on a dedicated origin. All cookies are HttpOnly,
SameSite Strict and scoped to the root. The session ID rotates on sign-in
and sign-out. The in-memory store keeps at most 512 sessions, favoring
signed-in sessions. Anonymous sessions expire after 30 minutes and signed-in
sessions after 24 hours. Restarting clears both. The optional 30-day
remember cookie is stateless. Sign-out clears it in the browser. Rotating
the verifier and restarting invalidates outstanding cookies.

Forms require the session's CSRF field. Opening a detail page marks the
displayed occurrence count viewed. The server rejects POSTs from other sites
and sibling origins using Fetch Metadata, with Origin and Referer checks when
supplied by older clients. A link from another site gets a small page that
loads the same address again, because the browser sends no Strict cookies with
the first request.
Queries, cookie headers and URL-encoded bodies each allow 8 KiB, 64 fields,
128 bytes per name and 1,024 per value. Duplicate keys are rejected, except in
cookies: other sites of the same domain set those, so the first one counts and
oversized ones are skipped. Settings POST bodies allow 64 KiB, 2,048 bytes per
value and 4,096 for the extra fields list. Each setting still has its own limit.

The inbox shows 100 issues per page. **Newest** (the default) puts issues
with the latest report first. **Most reports** uses the total shown on each
issue, including occurrences in log batches. Ties go to the latest report,
then to the fingerprint in ascending order. Changing order returns to page 1.
The dashboard and MCP `list_issues` accept `sort=newest` or `sort=reports`.
The dashboard omits the default from links and falls back to it for unknown
values. MCP rejects unknown values.

The picker lists up to 1,024 builds per product. Dashboard and MCP share
issue summaries, Copy text, release counts and percentage calculations.
All assets are compiled in. The CSP allows the local stylesheet and script
and two fixed inline event handlers by digest. The chart data is JSON in
an escaped HTML attribute. No page loads remote resources.

## MCP

Set `ICEBASE_MCP_TOKEN_SHA256` to the lowercase SHA-256 hex digest of a
random bearer credential. Keep the credential on the client. Without a
valid digest the endpoint returns 503. A nonempty Origin is refused.
See [the protocol inventory](PARITY.md#mcp-at-mcpphp) for request order,
lengths and error codes. The connection is plain HTTP, so terminate TLS
before forwarding requests to the loopback listener.

The four tools use shared application code.

- [Issue queries](../src/store/issue_queries.blood) return page totals, viewed counts,
  build and OS breakdowns and the oldest report for titles. The report
  offset is newest first. [Copy text](../src/mcp/report_copy.blood) leaves unread
  state untouched. Status changes resolve the batch before writing.
- [Release queries](../src/store/release_queries.blood) return unrounded counts
  for every series, including empty points, window totals and yesterday's
  comparison point. A temporary view shares distinct counts with settlement.
  [MCP formatting](../src/mcp/metrics_output.blood) rounds percentages at output.

The input decoder limits MCP envelopes, params and argument maps to 64
entries each. A query can return up to 1,024 rows, 1 MiB per row and
16 MiB total before decoding. A limit failure returns an internal error.
The `since` filter accepts SQLite date/time syntax and a separate signed
day offset, with a 128-byte input limit. PHP accepts more date expressions.
Malformed prefix diagnostics stop at a UTF-8 boundary within 64 bytes.

## Static Linux builds

In a fresh checkout run `blood pkg fetch` once. It downloads the packages named
in `package.lock` and checks them.

Run `make linux` with Blood 0.0.25, an ELF linker (`ld.lld` on PATH for
cross-compilation), and musl headers, startup objects and static libraries
for both targets. The outputs are `icebase-linux-x86_64` and
`icebase-linux-aarch64`. Both use `BLOOD_CPU=generic`.

The default sysroot is the system root with the target's `musl-dev`
files. Set `BLOOD_MUSL_SYSROOT` to a common sysroot or a directory
containing `musl-x86_64` and `musl-aarch64` sysroots. Each uses
`usr/include/<arch>-linux-musl` and `usr/lib/<arch>-linux-musl`.
For one target run `make linux-x86_64` or `make linux-aarch64`.
Use `file icebase-linux-*` to check the architecture and static linkage.

## Programs for macOS and Windows

`make macos` builds `icebase-macos-arm64` and `icebase-macos-x86_64` on a Mac with Apple Silicon.
`make windows` builds `icebase-windows-x86_64.exe` on Windows, with Visual Studio's C++ tools and Clang.
CI builds and tests all of them, the Intel program on an Intel Mac. Blood calls its Windows support
experimental. There Icebase only serves: `c/databases_windows.h` lists what it leaves out.

## Parity scope

| Required surface | Cases |
| --- | --- |
| Ingestion (enabled) | transport, java, stacks, combinations, groups, cli, dropped, rollback, busy, heartbeat, sessions, short_key |
| MCP (enabled) | titles, grouping, schema, existing, legacy, lifecycle, large_filter, rollup, ranking, access, protocol, arguments, changes, listing, short_bearer, long_bearer, copies |
| Dashboard (enabled) | live, charts, settlement, assets, signin, remember, filters, actions |
| Mixed (enabled) | escaping, disabled, misconfigured, unavailable |

The runner selects whole cases. [Dashboard checks](../tests/dashboard.py)
cover cookie rotation, expiry, failed attempts, paging, headers and escaping. [Extra MCP checks](../tests/mcp_limits.py)
exercise disabled credentials, storage loss and input boundaries.
[Ingestion checks](../tests/ingestion.py) exercise storage directly.
[Settings tests](../tests/settings.py) exercise startup failures, defaults,
two Java applications, escaped output and a source scan.
These tests are counted separately from parity.

After building, `python3 -B tests/memory.py` samples RSS before and after
all six cases in `reports.py` on one server. The parity runner itself
starts a fresh process per case.
