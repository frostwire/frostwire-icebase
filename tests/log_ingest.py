"""Log batches over loopback, including reopening the same database."""
import base64
from concurrent.futures import ThreadPoolExecutor
import http.client
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
import time

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from client import Client, HOST, equal, wire
from reports import CRASH
from run import credentials

KEY = secrets.token_hex(32)
OTHER = secrets.token_hex(32)
AUTH = {"Authorization": "Bearer " + KEY}
BATCH = dict(schema_version=1, report_type="log", platform="news", origin="web",
             source="php", level="warning", template="Missing key {value}",
             location="theme/file.php:12", count=80, batch_id=secrets.token_hex(16))


def digest(key):
    return hashlib.sha256(key.encode()).hexdigest()


@contextmanager
def receiver(folder):
    config = Path(folder) / "settings.toml"
    config.write_text(f'''retention_days = 1
[[app]]
id = "news"
kind = "logs"
digest = "{digest(KEY)}"
[[app]]
id = "jobs"
kind = "logs"
digest = "{digest(OTHER)}"
[[app]]
id = "demo"
kind = "server"
''')
    with socket.socket() as sock:
        sock.bind((HOST, 0))
        port = sock.getsockname()[1]
    data = Path(folder) / "data"
    data.mkdir(exist_ok=True)
    c = Client(data, port, *credentials())
    env = dict(ICEBASE_PORT=str(port), ICEBASE_DATA_DIR=str(data), ICEBASE_CLOCK_FILE=str(c.clock),
               ICEBASE_ADMIN_PASSWORD_HASH=base64.b64encode(c.password_hash).decode(),
               ICEBASE_MCP_TOKEN_SHA256=digest(c.token),
               ICEBASE_PRESENCE_HASH_KEY_B64=base64.b64encode(c.key).decode())
    proc = subprocess.Popen(["./icebase", "--config", config], env=env)
    try:
        for _ in range(200):
            assert proc.poll() is None
            try:
                with socket.create_connection((HOST, port), .2):
                    break
            except OSError:
                time.sleep(.02)
        else:
            raise AssertionError("no listener")
        yield c
        assert proc.poll() is None
    finally:
        c.connection.close()
        proc.terminate()
        proc.wait(timeout=5)


def listing(c, **filters):
    result = c.rpc("tools/call", dict(name="list_issues", arguments=filters))
    assert not result["isError"], result
    return json.loads(result["content"][0]["text"])["issues"]


def refusals(c):
    for headers in [{}, c.auth, {"Authorization": "Bearer " + OTHER},
                    dict(AUTH, authorization=AUTH["Authorization"])]:
        c.request("/", BATCH, 401, headers=headers)
    c.request("/", BATCH, 415, media="text/plain", headers=AUTH)
    c.request("/", wire(BATCH).ljust(2049), 413, headers=AUTH, chunked=True)
    for bad in [dict(BATCH, platform="demo"), dict(BATCH, template="peer 192.0.2.3"),
                dict(BATCH, count=True), dict(BATCH, location="../file.php:4"),
                b'{"co\\u0075nt":4,' + wire(BATCH)[1:], dict(CRASH, platform="news")]:
        c.post(bad, 400, headers=AUTH)
    c.post(BATCH, 400, media="application/vnd.icebase.probe+json",
           headers=dict(AUTH, **{"X-Icebase-Probe": "rollback"}))
    beat = dict(session_id=secrets.token_hex(16))
    c.post(beat, 400, "/presence.php")
    c.post(dict(beat, platform="news", app_version="one", app_build="1", crash_reports=0),
           400, "/presence.php")
    equal(c.tool("list_issues")["total"], 0)


def failed_insert(c, batch, expected):
    c.sql("CREATE TRIGGER refuse BEFORE INSERT ON reports BEGIN SELECT raise(ABORT,'fail'); END")
    c.request("/", batch, 503, headers=AUTH)
    equal(c.sql("SELECT occurrence_count FROM issues"), expected)
    c.sql("DROP TRIGGER refuse")


def writes(c):
    failed_insert(c, BATCH, [])

    def retry(_):
        conn = http.client.HTTPConnection(HOST, c.port, timeout=5)
        try:
            conn.request("POST", "/", wire(BATCH).ljust(2048), dict(AUTH, **{"Content-Type": "application/json"}))
            response = conn.getresponse()
            equal((response.status, response.read()), (202, wire({"accepted": True})))
        finally:
            conn.close()

    with ThreadPoolExecutor(max_workers=8) as pool:
        list(pool.map(retry, range(8)))
    c.post(BATCH, headers=AUTH)
    [(version, build, os, payload)] = c.sql("SELECT app_version,app_build,os_family,payload_json FROM reports")
    equal((version, build, os), ("unknown", "0", "linux"))
    equal(json.loads(payload), {k: v for k, v in BATCH.items() if k != "batch_id"})
    c.forbidden.update([KEY, digest(KEY), BATCH["batch_id"], "batch_id"])
    c.privacy()
    more = dict(BATCH, batch_id=secrets.token_hex(16), count=3)
    c.sql("UPDATE issues SET occurrence_count=9223372036854775806")
    c.request("/", more, 503, headers=AUTH)
    equal(c.sql("SELECT occurrence_count FROM issues"), [(9223372036854775806,)])
    c.sql("UPDATE issues SET occurrence_count=80")
    failed_insert(c, more, [(80,)])
    c.sql("UPDATE issues SET status='closed'")
    c.post(more, headers=AUTH)
    equal(c.sql("SELECT status FROM issues"), [("open",)])
    c.sql("UPDATE issues SET status='ignored'")
    c.at(7199)
    c.post(BATCH, headers=AUTH)
    equal(c.sql("SELECT occurrence_count FROM issues"), [(83,)])
    c.at(7200)
    c.post(BATCH, headers=AUTH)
    equal(c.sql("SELECT status,occurrence_count FROM issues"), [("ignored", 163)])


def limits(c):
    for i in range(1, 200):
        c.post(dict(BATCH, batch_id=f"{i:032x}"), headers=AUTH)
    last = dict(BATCH, batch_id="f"*32)
    c.request("/", last, 429, headers=AUTH)
    c.post(BATCH, headers=AUTH)
    c.post(dict(BATCH, platform="jobs"), headers={"Authorization": "Bearer " + OTHER})
    c.at(60)
    c.post(last, headers=AUTH)
    c.post(dict(CRASH, platform="demo"))
    bare = {k: v for k, v in BATCH.items() if k not in ("template", "location")}
    c.post(dict(bare, source="text", level="error", batch_id=secrets.token_hex(16)), headers=AUTH)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as folder:
        with receiver(folder) as c:
            refusals(c)
            writes(c)
            schema = c.sql("SELECT sql FROM sqlite_master")
        with receiver(folder) as c:
            c.post(BATCH, headers=AUTH)
            equal(c.sql("SELECT occurrence_count FROM issues"), [(243,)])
            equal(c.sql("SELECT sql FROM sqlite_master"), schema)
            limits(c)
    print("PASS log receiver")
