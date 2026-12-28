# Reports, presence and MCP

Run `make gates` to check, test, build and run parity. Start the release
binary with `./icebase`. It listens on loopback. Set `ICEBASE_PORT`
(default 8787) and `ICEBASE_DATA_DIR` (default current directory).
The directory must already exist. Use the same persistent, randomly
generated presence key across restarts. See [PARITY.md](PARITY.md) for
the environment variable formats.

The server handles `POST /`, `POST /presence.php` and `POST /mcp.php`.
The dashboard has no route yet. Leave
`ICEBASE_CLOCK_FILE` unset outside tests. With the variable set, each
request reads up to 32 bytes of Unix seconds from a regular file.
Missing or invalid values fall back to the wall clock.

The HTTP layer allows 512 open connections and caps bodies at 128 KiB, including presence. It can reject
larger messages before the application formats a JSON error. Reports and MCP
have a separate 64 KiB application limit. The two persistent databases
open lazily. A private in-memory SQLite database holds live counts
and two-hour deduplication keys. Its page budget is 32 MiB. At capacity,
a failed insert returns 503. A restart clears live state.

## MCP

Set `ICEBASE_MCP_TOKEN_SHA256` to the lowercase SHA-256 hex digest of a
random bearer credential. Keep the credential on the client. Without a
valid digest the endpoint returns 503. A nonempty Origin is refused.
See [the protocol inventory](PARITY.md#mcp-at-mcpphp) for request order,
lengths and error codes. The connection is plain HTTP, so terminate TLS
before forwarding requests to the loopback listener.

The four tools use shared application code.

- [Issue queries](../issue_queries.blood) return page totals, viewed counts,
  build and OS breakdowns and the oldest report for titles. The report
  offset is newest first. [Copy text](../report_copy.blood) leaves unread
  state untouched. Status changes resolve the batch before writing.
- [Release queries](../release_queries.blood) return unrounded counts
  for every series, including empty points, window totals and yesterday's
  comparison point. A temporary view shares distinct counts with settlement.
  [MCP formatting](../metrics_output.blood) rounds percentages at output.

The input decoder limits MCP envelopes, params and argument maps to 64
entries each. A query can return up to 1,024 rows, 1 MiB per row and
16 MiB total before decoding. A limit failure returns an internal error.
The `since` filter accepts SQLite date/time syntax and a separate signed
day offset, with a 128-byte input limit. PHP accepts more date expressions.
Malformed prefix diagnostics stop at a UTF-8 boundary within 64 bytes.

## Static Linux builds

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

## Parity scope

| Required surface | Cases |
| --- | --- |
| Ingestion (enabled) | transport, java, stacks, combinations, groups, cli, dropped, rollback, busy, heartbeat, sessions, short_key |
| MCP (enabled) | titles, grouping, schema, existing, legacy, lifecycle, large_filter, rollup, ranking, access, protocol, arguments, changes, listing, short_bearer, long_bearer, copies |
| Dashboard | live, charts, settlement, assets, signin, remember, filters, actions |
| Mixed | escaping, disabled, misconfigured, unavailable |

The runner selects whole cases. The eight dashboard and four mixed
cases await dashboard support. [Extra MCP checks](../tests/mcp_limits.py)
exercise disabled credentials, storage loss and input boundaries.
[Ingestion checks](../tests/ingestion.py) exercise storage directly.
These tests are counted separately from parity.

After building, `python3 -B tests/memory.py` samples RSS before and after
all six cases in `reports.py` on one server. The parity runner itself
starts a fresh process per case.
