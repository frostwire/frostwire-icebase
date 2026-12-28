# Working on Icebase

Read `docs/DESIGN.md` first, then `docs/PARITY.md` before you change what the server answers.
The compiler has its own manual: `blood guide`.

| Folder | What is in it |
| --- | --- |
| `src/` | Start, routes, commands and settings |
| `src/ingest/` | Reports and heartbeats: checking, grouping, titles, counting |
| `src/store/` | SQLite tables and queries, comparing two servers |
| `src/dashboard/` | Sign-in, pages, charts |
| `src/mcp/` | Tools for coding agents |
| `src/setup/` | `setup`, `doctor`, `password`, `uninstall` |
| `c/` | SQLite, bcrypt, SHA-256 and the thin layer over them |
| `client/` | The Java library |
| `tests/` | Unit tests (`*.blood`), the built program from outside (`*.py`), `parity/` with the PHP server |

1. `make gates` before every commit. Never commit on red. `make` lists the other targets.
2. A bug fix comes with a test that fails without it.
3. Everything that arrives over HTTP is hostile: bound it, and never stop the server on it.
4. Reports never carry a user, an address, a message or a path. A new field needs a declared type
   and a limit.
5. Applications in the field can't be changed: `POST /`, `/presence.php` and `/mcp.php` keep working.
6. Words that belong to FrostWire live in `examples/frostwire.toml`, never in the source.
7. A new dependency needs a line in `DEPENDENCIES.md`. The project is MIT: don't copy from GPL code.
8. What users notice gets a line in the UNRELEASED section of `changelog.txt`, most important first.
9. The README says what works today, not what is planned.
10. Never tag or publish unasked. The repository is public: no server names, paths, keys or real reports.
