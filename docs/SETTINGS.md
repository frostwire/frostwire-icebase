# Application settings

With no file, Icebase accepts one Java application called **Application** with
id `app`. Send that id as `platform` on reports and heartbeats. Use it as
`product` in MCP and dashboard queries. For more applications, start with
[the server and Swing example](../examples/java.toml).

```toml
site = "Paper Kite"

[[app]]
id = "ledger"
name = "Paper Ledger"
kind = "server"
packages = "example.ledger. example.shared."
field.queue_depth = "int:500 Queue depth"
```

Icebase reads `/etc/icebase/icebase.toml` once at startup. To use another file,
pass its path to both commands. A missing explicit file is an error.

```sh
./icebase check-config --config examples/java.toml
./icebase serve --config examples/java.toml
```

The check exits zero on success without opening a database or listening.
Restart to apply changes. Keep secrets in the [environment](INGESTION.md).
Never put passwords, hashes, tokens or keys in TOML.

## File format

Use this subset of TOML in a regular UTF-8 file of at most 65,536 bytes.
Use one assignment per line, blank lines and whole-line `#` comments.
Strings are nonblank, double quoted, with `\"` and `\\` for quotes and
backslashes. Write Unicode directly. No controls, arrays or multiline values.
All sizes below are bytes. Put server keys first, then up to 16 `[[app]]`
sections. Start each with a unique `id`. No sections means the default app.
The first app opens by default and is the default for MCP release metrics.
Unknown keys, duplicate assignments and invalid values stop startup.

### Server keys

| Key | Type and limit | Default | Example |
|---|---|---|---|
| `site` | string 80, page heading | Icebase | `"Paper Kite"` |
| `port` | integer 1–65535, overridden by `ICEBASE_PORT` | 8787 | `8788` |

Most servers need no more. The rest is [below](#special-cases).

Unknown applications get HTTP 400 `unknown_application` before storage.
Generic errors retain the older `invalid_report` and `invalid_presence` bodies.
A heartbeat with only a session id counts toward the first app's activity
unless rejected. Give each run its own random session id across all apps.

### Application keys

These are the ones to look at. `id`, `name`, `kind` and `packages` are enough to start.

| Key | Type and limit | Default | Example |
|---|---|---|---|
| `id` | string 1–32, lowercase ASCII letter then lowercase letters, digits, underscores or hyphens. Reserved names are all, other, unknown and default | required | `"ledger"` |
| `name` | string 80 | id | `"Paper Ledger"` |
| `kind` | string, server, desktop, android or native | server | `"desktop"` |
| `packages` | string of own prefixes | none | `"example.ui. example.core."` |
| `reporters` | string of class or module prefixes excluded from titles and own frames | none | `"example.ui.Probe"` |
| `freeze_since` | version string, first release sending stall counts | unset | `"2.1"` |
| `field.NAME` | string 200, up to 16 optional fields | none | `"bool Batch mode"` |
| `version`, `build` | string rules below | token | `"version"`, `"digits"` |

**Stack rules.** Separate up to 16 distinct prefixes or tags per list with
single spaces, 2048 bytes total. Prefixes are at most 128 bytes. End packages
with `.` for Java or `::` for native symbols. Java prefers own frames, then
application code over runtime and framework frames. Legacy preserves Swing
dispatch boundaries and the old ranking. Own grouping uses the class and
method of matching frames, so an issue stays the same when lines move in a new
release. Without a matching frame it uses the entire stack with line numbers. Native uses the panic
location and adds an own caller outside the source root. Desktop also drops
known toolkit stalls. Tags start with a lowercase letter and allow lowercase
letters, digits and hyphens up to 32 bytes. Omit the colon. Dropped stalls get
202 without storage. Ignored ones start ignored. Leading `process-stall:` wins.

**Fields.** Choose a new lowercase ASCII name up to 48 bytes, letter first,
then letters, digits or underscores. Use `"type Label"` with a label up to 80
bytes. Types are `bool`, `enum:small,large` (100 bytes of distinct comma-separated
token choices), `int:N` (0 through N, maximum 1099511627776), `oom:N` (same,
only out-of-memory crashes), `text:N` (printable ASCII) or `version:N` (version
characters). String values take 1–N bytes, N up to 800. Prefer enums and
counts to text. Optional suffixes in `"bool+duration@uptime_s Ready"` require
both fields together and position this one after a built-in environment key.
Otherwise fields appear last in declaration order.

**Releases.** All values are strings. Tokens allow 1–32 ASCII letters,
digits or `_.-`. Version also allows `+`. Digits allows 1–9 decimal digits.
Printable allows 1–32 printable ASCII bytes for older reports. Filters accept
only the configured subset. A higher build reopens closed issues. Numeric
order requires incoming digits and compares SQLite integer casts. Lexical
uses byte order. Activity ranks first in charts, build breaks ties. Natural
version order compares numeric components and prerelease stages within a
build. Coverage text explains when reporting began. Only an actual stall
count, including zero, qualifies a session for the stall-free rate.

## Special cases

The defaults suit a new application. These keys change wording, or keep data
and clients from before this server working. [FrostWire](../examples/frostwire.toml)
uses most of them.

### Server

| Key | Type and limit | Default | Example |
|---|---|---|---|
| `mark`, `mark_size` | string 80 and integer 8–96 pixels, empty pane | · and 38 | `"+"`, `32` |
| `instructions` | string 1024, MCP introduction | site and tool guide | `"Review issues here."` |
| `product_help`, `metrics_help` | strings 1024, MCP tool descriptions | app names and coverage | `"Choose an app."`, `"Sessions by build."` |
| `mcp_build` | string, token or digits | token | `"digits"` |
| `errors` | string, specific or generic | specific | `"generic"` |
| `legacy_presence` | string, first or reject | first | `"reject"` |

### Application

| Key | Type and limit | Default | Example |
|---|---|---|---|
| `frames` | string, java or legacy | java | `"legacy"` |
| `grouping` | string, own or stack | own | `"stack"` |
| `process_group` | string, build or stack for `process-stall:`, `starved:` and `idle-stall:` reports | build | `"stack"` |
| `source_root` | string 80, relative native source directory ending in / | src/ | `"lib/"` |
| `ignore_tags`, `drop_tags` | strings of stall tags | none | `"idle slow"`, `"sampling"` |
| `heartbeat_version`, `heartbeat_build` | same rules | respective report rules | `"token"`, `"digits"` |
| `build_filter` | string, token or digits for dashboard | token | `"digits"` |
| `order` | string, numeric or lexical build order | numeric | `"lexical"` |
| `version_order` | string, natural or lexical | natural | `"lexical"` |
| `label` | string, both or version | both | `"version"` |
| `unknown_release` | token string reserved for legacy beats | unknown | `"unversioned"` |
| `other_label` | string 80, grouped releases | All other versions | `"Others"` |
| `short_name`, `empty_name` | strings 80, coverage and empty chart wording | name | `"Ledger"`, `"Ledger"` |
| `session_unit` | string 80 | app | `"worker"` |
| `stall_description` | string 200, include client threshold if known | stall report, EDT for desktop | `"stall report (over 30 seconds)"` |
| `live_group` | string with id syntax, share live counts under this key | id | `"suite"` |
| `tab` | string, always or active (once reported or selected) | always | `"active"` |
| `cookie` | string, id or shared (old unsuffixed build cookie, first app only) | id | `"shared"` |

Keep ids, grouping rules and the legacy release marker stable across restarts.
Changing them can separate future reports from old issues or change counts.
For databases of the original FrostWire server use [its file](../examples/frostwire.toml)
without conversion.
