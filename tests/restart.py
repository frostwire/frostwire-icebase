#!/usr/bin/env python3
"""A server started right after the last one ended has to get its port back."""
import http.client
import os
import socket
import subprocess
import tempfile
import time

with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]


def start(folder):
    return subprocess.Popen(["./icebase", "serve", "--config", "examples/java.toml"], stderr=subprocess.PIPE,
                            env={"ICEBASE_PORT": str(port), "ICEBASE_DATA_DIR": folder})


def answers(server):
    for _ in range(150):
        assert server.poll() is None, server.stderr.read()
        try:
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
            conn.request("GET", "/")
            return conn.getresponse().status == 405
        except OSError:
            time.sleep(.02)
        finally:
            conn.close()
    return False


with tempfile.TemporaryDirectory() as folder:
    for _ in range(20):
        server = start(folder)
        try:
            assert answers(server)
        finally:
            server.terminate()
            server.wait(5)
            server.stderr.close()
    with socket.socket() as other:
        other.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        for attempt in range(100):  # The last server's port lingers here too.
            try:
                other.bind(("127.0.0.1", port))
                break
            except OSError:
                time.sleep(.02)
        other.listen()
        server = start(folder)
        message = server.communicate(timeout=10)[1].decode()
        assert server.returncode == 1 and f"port {port} is taken" in message, message
print("PASS twenty restarts and a taken port")
