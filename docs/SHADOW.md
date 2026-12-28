# Try Icebase alongside a running server

Keep the existing server authoritative. Give Icebase a private copy of the
same history and mirror only incoming reports and heartbeats. Run for at
least seven consecutive days without unexplained differences before deciding
whether to switch. A successful database comparison covers only stored data.

## Start from the same point

1. Check that both implementations speak the same [protocol](PARITY.md),
   use the same application IDs, grouping rules, build order and drop filters,
   and support the [SQLite schema](../src/store/schema.blood). Configure the same
   persistent presence key securely on both. Synchronize their clocks.
2. Prepare a separate service account, private writable data directory and
   loopback listener for the shadow. Set its own memory limit, for example
   with systemd's `MemoryMax=` sized from a load test. Keep the original
   databases inaccessible to the shadow service. Give its dashboard a
   separate protected origin with equivalent sign-in controls.
3. Briefly drain writes, including operator actions. Use SQLite's backup API
   or the SQLite shell's `.backup` on **each** database into a fresh folder.
   Keep the filenames `icebase.sqlite3` and `release-metrics.sqlite3`.
   Copying a live main file can miss journaled changes. Both databases must
   already exist. Use separate regular files, owned by the shadow account
   with mode 0600. Never use links. Run the initial comparison before
   starting the shadow, since normal server startup can upgrade old tables.
4. Set `ICEBASE_DATA_DIR` to the copy and `ICEBASE_PORT` to the unused
   port. Start `icebase serve --config SETTINGS_FILE`. Enable mirroring
   before resuming traffic. Record any gap and restart the trial if needed.

## Send only the two POSTs

This nginx sketch assumes two locally defined HTTP upstream groups,
`primary_backend` and `shadow_backend`. Adapt the primary handlers to
your existing routing. Preserve authentication, request limits and other
locations. The exact locations route non-POSTs directly to the original.
The named location preserves the method and body and uses the original
server for the client response. The internal subrequest forwards the body
and media type without client address headers, cookies or credentials.

```nginx
# In http, outside server
map $request_uri $shadow_path {
    default                 "";
    ~^/([?]|$)              /;
    ~^/presence([.]php)?([?]|$) /presence.php;
}

# Inside the existing server
location = / {
    error_page 418 = @mirror_post;
    if ($request_method = POST) { return 418; }
    proxy_pass http://primary_backend;
}
location ~ ^/presence([.]php)?$ {
    error_page 418 = @mirror_post;
    if ($request_method = POST) { return 418; }
    proxy_pass http://primary_backend;
}
location @mirror_post {
    mirror /_shadow_copy;
    mirror_request_body on;
    proxy_pass http://primary_backend;
}
location = /_shadow_copy {
    internal;
    if ($shadow_path = "") { return 204; }
    proxy_pass_request_headers off;
    proxy_set_header Content-Type $content_type;
    proxy_connect_timeout 1s;
    proxy_send_timeout 1s;
    proxy_read_timeout 1s;
    proxy_next_upstream off;
    proxy_pass http://shadow_backend$shadow_path;
}
```

Use `nginx -t` and reload. Verify outgoing paths and request counts with
synthetic traffic, including a GET and an MCP POST that must stay on the
primary. The [mirror module](https://nginx.org/en/docs/http/ngx_http_mirror_module.html)
ignores the copy's answer but buffers the body, and the copy can keep a
connection busy. The one-second [proxy timeouts](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_read_timeout)
apply to connecting and gaps between operations. Use a deadline at the
upstream if a strict one-second total is required. Track subrequest failures,
timeouts and restarts separately without logging bodies or client identities.

## Daily procedure

Use an account that can read both directories. Only the status application
step needs write access to the new reports database. Run at a quiet time,
after rollup and away from the hour boundary. Save the output and exit
status of each step privately.

```sh
icebase compare OLD_FOLDER NEW_FOLDER --json
icebase copy-status OLD_FOLDER NEW_FOLDER --dry-run
icebase copy-status OLD_FOLDER NEW_FOLDER
icebase compare OLD_FOLDER NEW_FOLDER
```

First record the unmodified comparison. Investigate any status change
that cannot be traced to an operator. Drain outstanding mirrors and pause
operator edits for status synchronization. Review the preview before applying.
Use the **last comparison** for the day's decision. Never replay yesterday's
list of closures. A later higher build may already have reopened an issue on
both sides. Each invocation reads current status afresh. Apply reserves the
new database for writing before reading the old snapshot, so a subsequent
report on the new side runs after the copy and can reopen the issue. An
in-flight mirror already ahead of the primary can still race, hence the drain.
If traffic cannot be drained, repeat the check after it catches up.

Only the status of common fingerprints changes. The old database stays
read-only. The preview opens both read-only. Apply uses a single transaction.
Treat lines marked pending as changes only after the commit summary. On an
error inspect the result and rerun. Both commands refuse directory aliases.

## Read the result

- **0** means all in-scope rows agree apart from listed explanations.
  Check coverage, especially exclusions and partial issues, before relying on it.
- **1** means at least one unexplained difference. Investigate it even if
  the two row totals match.
- **2** means comparison failed. Fix access, locking, schema, data or
  scratch space before retrying. Never count a failed or missing run as a pass.

`--since` is inclusive and `--until` exclusive. Supply UTC in
`YYYY-MM-DDTHH:MM:SSZ` form. By default all history is included up to
two minutes before starting the older read. An earlier upper bound wins.
Filters apply independently, so a report straddling a cutoff can look
missing. Repeat with a wider settled interval. Only complete UTC hours and
days inside the window are included, including for session hours.

The table shows included old and new rows, equal pairs, different pairs
or unmatched individual rows, and explained pairs. A changed key can
produce two missing rows. Examples are capped at 20 per kind. Text is
sanitized and shortened. Payload values are SHA-256 prefixes and hashes
are limited to 12 characters.

- **Reports** use the multiset of stored `report_nonce` values (32 lowercase
  hex digits). Both reference implementations remove the nonce before storing,
  so normally all reports use whole-row matching, as do invalid nonces. Identical content
  cancels first, with duplicate timestamps paired in order within five
  seconds. Remaining rows line up by nonce, or fingerprint for diagnostics
  only. The generated ID is ignored. A byte change still fails when SQLite's
  JSON tree comparison finds the same paths and values. This distinguishes
  serialization changes from content changes. Malformed JSON fails the run.
- **Issues** use the fingerprint and current status. For issues active
  since the lower bound, compare lifetime counts after subtracting each
  side's reports at or beyond the upper bound. Keep first seen and recover
  a last seen overwritten in that tail from the latest earlier report.
  Exclude issues wholly accounted for by the tail. Count affected
  fingerprints once as partial, since overwritten history cannot be verified
  directly. First and last seen have the same five-second tolerance as
  receipt times. Status has no historical snapshot. Both dashboards mark
  the displayed occurrence count viewed on opening details. Those reads
  are independent, so `viewed_count` is excluded. Computing both titles with
  one implementation would miss a renderer disagreement. Parity tests
  check titles against expected results.
- **Metrics** compare all stored release counters, rollup markers and session
  flags. Disjoint nonempty sets of session hashes suggest different keys.
  The sole explanation is `hour_boundary`. After matching exact session
  keys, a remaining identical hash, release and flags in adjacent UTC hours
  can result from one heartbeat crossing the hour in transit. Each row
  participates once. Review these pairs. They are evidence, not proof.
  Aggregate or rollup differences still fail because those rows lack
  session identity.

### JSON contract

`--json` writes one object. `equal` is boolean. Failure returns false with
`error` and exit 2. Successful reads include the following fields.

| Field | Meaning |
| --- | --- |
| `oldest_read`, `since`, `until` | Unix seconds, effective bounds, year 0000 for no lower limit |
| `tables` | Object keyed by stored table name, each with integer `old`, `new`, `equal`, `different`, `explained` |
| `tables.*.excluded`, `tables.*.before_since` | [old, new] excluded totals and lower-bound subset. Subtract for upper-bound exclusions |
| `without_nonce`, `partial_issues`, `max_received_gap` | [old, new] fallback counts, affected issues, largest paired receipt gap in seconds |
| `keys_probably_differ`, `notes` | Boolean warning and scope text |
| `kinds` | `column`, `time_gap`, `missing`, `json_encoding`, `hour_boundary`, each with an event `count` and `examples` array of string fields `key`, `column`, `old`, `new`. One row can cause several events |

### Limits and evidence

`compare` copies each database to a private temporary file and works on that copy, with
an integrity check. A server can't write while its database is being copied. The file is
read once beforehand, so this is short: a server writing all the time next to 185 MiB
databases waited 0.4 seconds at most on a Mac. The copies need as much
free temporary space as the databases, and `SQLITE_TMPDIR` can name another
folder. `copy-status` leaves the integrity check to `compare`, since it keeps the new
database locked. Waiting for a lock ends after two seconds. Rollback journals and the current UTF-8 schema are
required. WAL is rejected because readers can change shared memory. There
is no migration. The private
scratch database is capped at 8 GiB, SQLite heap at 96 MiB and source rows
at 1 MiB. Allow additional private temporary disk space for SQLite sorts.
A narrow time window still scans history for counters and validation.

**Tested locally** with synthetic databases, concurrent uncommitted writers,
two Icebase processes receiving the same requests and status synchronization.
Run `python3 -B tests/compare.py --large` for the separate size test.
On macOS, 100,000 reports per side with unique nonces and approximately
300-byte synthetic payloads took 1.49 seconds and 22.53 MiB peak RSS
during parallel builds. This measures the comparator only.

The original PHP server and Icebase were also given the same recorded
requests, about 1,800 reports, heartbeats and invalid bodies with the same clock. Their
databases were equal, except in three groups where the test itself changed one side: it
edited a database, made one fail, or turned the clock back.

An hour or day is totalled by the first request after it has settled, and opening the
statistics on one side counts as such. So let a few minutes of traffic pass after
the full hour before comparing.

**Untested here** are the nginx configuration, production traffic, resource
isolation and failover. Separately
compare dashboard pages, MCP answers, refused and dropped requests,
delivery logs, CPU, memory and response times. Databases cannot distinguish
two refusals from two undelivered requests.

## Stop or switch

Restore the original locations and remove the mirror, internal handler and
map. Test and reload nginx, drain copies, then stop the shadow. Retain or
dispose of the private copy according to the same rules as the original.
To switch, drain, synchronize and compare once more, reverse the upstream
roles and keep mirroring for another week. Reverse the status-copy direction
as well. Keep the previous routing ready for rollback.
