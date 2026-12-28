#!/usr/bin/env python3
"""The guide and a starting server say how to support development, once. Commands with JSON do not."""
import http.client
import os
import socket
import subprocess
import tempfile
import time

LINE = "Support development: https://www.frostwire.com/give\n"

for args in (["help"], ["--help"], ["setup", "--help"]):
    out = subprocess.run(["./icebase", *args], capture_output=True, text=True, check=True).stdout
    assert out.startswith("Usage: icebase") and out.endswith(LINE) and out.count(LINE) == 1, out

check = subprocess.run(["./icebase", "check-config", "--config", "examples/java.toml"],
                       capture_output=True, text=True, check=True)
assert check.stdout == check.stderr == "", check

with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
with tempfile.TemporaryDirectory() as folder:
    server = subprocess.Popen(["./icebase", "serve", "--config", "examples/java.toml"],
                              stderr=subprocess.PIPE, text=True,
                              env={"ICEBASE_PORT": str(port), "ICEBASE_DATA_DIR": folder})
    try:
        for _ in range(150):
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
            try:
                conn.request("GET", "/")
                assert conn.getresponse().status == 405
                break
            except OSError:
                time.sleep(.02)
            finally:
                conn.close()
        else:
            raise AssertionError("no answer")
    finally:
        server.terminate()
        out = server.communicate(timeout=5)[1]
    assert out == f"Icebase is listening on http://127.0.0.1:{port}\n{LINE}", out
print("PASS support line in the guide and at the start")
