#!/usr/bin/env python3
"""The dashboard, heartbeats and MCP answer under their short addresses and under the original .php ones."""
import base64
import http.client
import json
import os
import re
import socket
import subprocess
import tempfile
import time

with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]


def ask(method, path, body=None, **headers):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
    try:
        conn.request(method, path, body, headers)
        r = conn.getresponse()
        return r.status, r.getheader("Location"), r.read().decode()
    finally:
        conn.close()


with tempfile.TemporaryDirectory() as folder:
    server = subprocess.Popen(["./icebase", "serve", "--config", "examples/java.toml"], stderr=subprocess.DEVNULL, env={
        "ICEBASE_PORT": str(port), "ICEBASE_DATA_DIR": folder,
        "ICEBASE_PRESENCE_HASH_KEY_B64": base64.b64encode(os.urandom(32)).decode()})
    try:
        for _ in range(150):
            try:
                ask("GET", "/")
                break
            except OSError:
                time.sleep(.02)
        assert ask("GET", "/", Accept="text/html,*/*;q=0.8")[:2] == (303, "admin")
        assert ask("GET", "/")[0] == ask("GET", "/", Accept="*/*")[0] == 405
        for end in ("", ".php"):
            status, _, page = ask("GET", "/admin" + end)
            assert status == 200 and 'action="?"' in page, page
            assert not re.search(r'(?:href|action)="admin(?:\.php)?[?"]', page), page
            beat = json.dumps({"session_id": os.urandom(16).hex()})
            assert ask("POST", "/presence" + end, beat, **{"Content-Type": "application/json"})[0] == 200
            assert ask("GET", "/presence" + end)[0] == 405
            assert ask("POST", "/mcp" + end, "{}", **{"Content-Type": "application/json"})[0] == 503
        assert ask("GET", "/other.php")[0] == 404
    finally:
        server.terminate()
        server.wait(timeout=10)
