#!/usr/bin/env python3
"""`icebase run FOLDER` on Linux, macOS and Windows: python3 tests/run.py [PROGRAM]."""
import http.client
import json
import os
import re
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time
import urllib.parse
from contextlib import closing
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from reports import CRASH, FRAME
from live_settings import exercise

PROGRAM = str(Path(sys.argv[1] if len(sys.argv) > 1 else "icebase").resolve())
JSON = {"Content-Type": "application/json"}
REPORT = dict(CRASH, platform="app", stack_frames=[FRAME])

with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    PORT = s.getsockname()[1]
ENV = {k: v for k, v in os.environ.items() if not k.startswith("ICEBASE_")} | {"ICEBASE_PORT": str(PORT)}


def ask(method, path, body=None, headers={}):
    with closing(http.client.HTTPConnection("127.0.0.1", PORT, timeout=10)) as conn:
        conn.request(method, path, body, headers)
        answer = conn.getresponse()
        return answer.status, answer.read().decode(), answer.getheader("Set-Cookie")


class Server:
    def __init__(self, folder, log):
        self.folder, self.log = folder, log

    def __enter__(self):
        with open(self.log, "wb") as out:
            self.process = subprocess.Popen([PROGRAM, "run", str(self.folder)], stdin=subprocess.DEVNULL, stdout=out, stderr=out, env=ENV)
        end = time.monotonic() + 20
        while True:
            assert self.process.poll() is None and time.monotonic() < end, self.said()
            try:
                ask("GET", "/admin")
                return self
            except OSError:
                time.sleep(.05)

    def __exit__(self, *_):
        self.process.terminate()
        self.process.wait(20)

    def said(self):
        return Path(self.log).read_text("utf-8")


def issues(token):
    call = dict(jsonrpc="2.0", id=1, method="tools/call", params=dict(name="list_issues", arguments={}))
    status, body, _ = ask("POST", "/mcp", json.dumps(call), JSON | {"Authorization": "Bearer " + token, "Accept": "application/json"})
    return status, body


def failed(*args):
    done = subprocess.run([PROGRAM, *args], capture_output=True, text=True, encoding="utf-8", env=ENV, stdin=subprocess.DEVNULL, timeout=20)
    assert done.returncode, done
    return done.stderr


with tempfile.TemporaryDirectory() as tmp:
    # A user name can hold any letter, so the folder has some.
    folder, log = Path(tmp) / "Kōri datos", Path(tmp) / "log"
    with Server(folder, log) as server:
        first = server.said()
        password, token = (re.search(name + r": ([0-9a-f]+)\n", first.replace("\r", "")).group(1) for name in ("password", "token"))
        assert f"http://127.0.0.1:{PORT}/admin" in first, first
        status, body, _ = ask("POST", "/", json.dumps(REPORT), JSON)
        assert status == 202, body
        status, body = issues(token)
        assert status == 200 and "Failure in Box.run" in body, (status, body)
        assert issues("0" * 64)[0] == 401
        _, page, cookie = ask("GET", "/admin")
        form = dict(re.findall(r'<input type="hidden" name="([^"]+)" value="([^"]*)"', page))
        for typed, wanted in ((password[::-1] + "x", None), (password, 303)):
            status, page, _ = ask("POST", "/admin", urllib.parse.urlencode(form | {"username": "admin", "password": typed}),
                                  {"Content-Type": "application/x-www-form-urlencoded", "Cookie": cookie.split(";")[0],
                                   "Origin": f"http://127.0.0.1:{PORT}"})
            assert (status == 303) == (wanted == 303), (status, page[:500])
        if os.name == "posix":
            assert folder.stat().st_mode & 0o777 == 0o700
            assert {p.name: p.stat().st_mode & 0o777 for p in folder.iterdir()} == {"icebase.env": 0o600, "icebase.sqlite3": 0o600}
    # The next start keeps the reports and the sign-in, and says no secret again.
    with Server(folder, log) as server:
        again = server.said()
        assert password not in again and token not in again and "token" not in again, again
        assert "Failure in Box.run" in issues(token)[1]
        assert "taken" in failed("run", str(folder))
    with closing(sqlite3.connect(folder / "icebase.sqlite3")) as db:
        assert db.execute("PRAGMA integrity_check").fetchone() == ("ok",)
    exercise(folder, log, Server, PORT, password, token, issues)
    (folder / "icebase.env").write_text("damaged\n")
    assert "Delete it" in failed("run", str(folder))
    (folder / "icebase.toml").write_text("nonsense = 1\n")
    assert "line 1" in failed("run", str(folder))
    if not sys.platform.startswith("linux"):
        assert "icebase run" in failed("setup", "--yes")
print("PASS run")
