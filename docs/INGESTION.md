# Report and presence ingestion

Run `make gates` to check, test, build and run parity. Start the release
binary with `./icebase`. It listens on loopback. Set `ICEBASE_PORT`
(default 8787) and `ICEBASE_DATA_DIR` (default current directory).
The directory must already exist. Use the same persistent, randomly
generated presence key across restarts. See [PARITY.md](PARITY.md) for
the environment variable formats.

Only `POST /` and `POST /presence.php` are implemented. The credential
readers for the dashboard and MCP have no HTTP routes yet. Leave
`ICEBASE_CLOCK_FILE` unset outside tests. With the variable set, each
request reads up to 32 bytes of Unix seconds from a regular file.
Missing or invalid values fall back to the wall clock.

The HTTP layer allows 512 open connections and caps bodies at 128 KiB, including presence. It can reject
larger messages before the application formats a JSON error. Reports
have a separate 64 KiB application limit. The two persistent databases
open lazily. A private in-memory SQLite database holds live counts
and two-hour deduplication keys. Its page budget is 32 MiB. At capacity,
a failed insert returns 503. A restart clears live state.

## Parity scope

| Required surface | Cases |
| --- | --- |
| Ingestion alone, run unchanged by `make parity` | transport, java, stacks, combinations, groups, cli, dropped, rollback, busy, heartbeat, sessions, short_key |
| MCP | titles, grouping, schema, existing, legacy, lifecycle, large_filter, rollup, ranking, access, protocol, arguments, changes, listing, short_bearer, long_bearer, copies |
| Dashboard | live, charts, settlement, assets, signin, remember, filters, actions |
| Both | escaping, disabled, misconfigured, unavailable |

The runner selects whole cases. Mixed cases cannot run in full until
their reads, authentication or status changes exist. In particular,
read-triggered settlement and the timed list filter need the read APIs.
[Supplemental checks](../tests/ingestion.py) exercise the file, migration,
issue, settlement and outage behavior directly. Blood tests use the
suite's synthetic title vectors and check the live windows. These checks
are counted separately.

After building, `python3 -B tests/memory.py` samples RSS before and after
all six cases in `reports.py` on one server. The parity runner itself
starts a fresh process per case.
