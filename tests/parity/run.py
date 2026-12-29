# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import argparse
import base64
import hashlib
import http.client
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import traceback
from contextlib import contextmanager, suppress

sys.dont_write_bytecode = True
from client import Client, HOST
from password import fixture
from storage import seed_existing, seed_legacy


def php_command(source, root, data, port):
    for name in ('public', 'src'):
        shutil.copytree(source / name, root / name)
    config = root / 'src/icebase_config.php'
    code = config.read_text()
    mount = '/' if sys.platform.startswith('linux') else str(root)
    for key, value in [('EBS_ROOT', mount), ('DATABASE_DIRECTORY', str(data))]:
        quoted = value.replace('\\', '\\\\').replace("'", "\\'")
        code, count = re.subn(rf"(?m)^const ICEBASE_{key} = .*?;",
                              lambda m: f"const ICEBASE_{key} = '{quoted}';", code)
        if count != 1:
            raise ValueError(f'unexpected config for {key}')
    config.write_text(code)
    prepend = Path(__file__).with_name('prepend.php').resolve()
    return ['php', '-d', f'auto_prepend_file={prepend}', '-d', f'session.save_path={root}',
            '-d', 'session.save_handler=files', '-d', 'disable_functions=time,gmdate', '-d', 'display_errors=0',
            '-d', 'date.timezone=UTC', '-S', f'{HOST}:{port}', '-t', str(root / 'public')]


def credentials():
    password, encoded = fixture()
    return password, encoded, secrets.token_urlsafe(18) + '._~+/=-X', secrets.token_bytes(32)


@contextmanager
def server(args, keys, case):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp).resolve()
        data = root / 'data'
        data.mkdir()
        with socket.socket() as sock:
            sock.bind((HOST, 0))
            port = sock.getsockname()[1]
        password, verifier, token, presence_key = keys
        if case == 'access':
            token = secrets.token_hex(128)
        if case == 'short_bearer':
            token = token[:31]
        if case == 'long_bearer':
            token = secrets.token_hex(128) + 'a'
        client = Client(data, port, password, verifier, token, presence_key)
        if case == 'existing':
            seed_existing(client)
        if case == 'legacy':
            seed_legacy(client)
        env = {k: v for k, v in os.environ.items()
               if not k.startswith(('ICEBASE_', 'PHP_CLI_SERVER_'))}
        env.update(ICEBASE_DATA_DIR=str(data), ICEBASE_PORT=str(port),
                   ICEBASE_CLOCK_FILE=str(client.clock), TZ='UTC')
        if case != 'disabled':
            env.update(ICEBASE_ADMIN_PASSWORD_HASH=base64.b64encode(client.password_hash).decode(),
                       ICEBASE_MCP_TOKEN_SHA256=hashlib.sha256(client.token.encode()).hexdigest(),
                       ICEBASE_PRESENCE_HASH_KEY_B64=base64.b64encode(client.key).decode())
        if case == 'misconfigured':
            env.update(ICEBASE_ADMIN_PASSWORD_HASH='!', ICEBASE_MCP_TOKEN_SHA256='!',
                       ICEBASE_PRESENCE_HASH_KEY_B64='!')
        if case == 'short_key':
            env['ICEBASE_PRESENCE_HASH_KEY_B64'] = base64.b64encode(secrets.token_bytes(31)).decode()
        cmd = args.command
        if args.target == 'php':
            cmd = php_command(args.php_source, root, data, port)
        proc = subprocess.Popen(cmd, env=env, start_new_session=True, stdin=subprocess.DEVNULL,
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            deadline = time.monotonic() + 8
            while proc.poll() is None:
                try:
                    with socket.create_connection((HOST, port), .2):
                        break
                except OSError:
                    if time.monotonic() >= deadline:
                        raise TimeoutError('server did not start')
                    time.sleep(.025)
            else:
                raise RuntimeError(f'server exited during startup ({proc.returncode})')
            client.connection = http.client.HTTPConnection(HOST, port, timeout=8)
            try:
                yield client
            finally:
                client.connection.close()
            if proc.poll() is not None:
                raise RuntimeError('server exited during case')
        finally:
            with suppress(ProcessLookupError):
                os.killpg(proc.pid, signal.SIGTERM)
            try:
                proc.wait(timeout=2)
            finally:
                with suppress(ProcessLookupError):
                    os.killpg(proc.pid, signal.SIGKILL)
                proc.wait()


def main():
    import reports
    import titles
    import filters
    import storage
    import presence
    import admin
    import mcp
    import formatting
    import failures
    cases = [case for module in (reports, titles, filters, storage, presence, admin, mcp, formatting, failures)
             for case in module.CASES]
    parser = argparse.ArgumentParser()
    parser.add_argument('--target', choices=['php', 'command'], required=True)
    parser.add_argument('--php-source', type=Path)
    parser.add_argument('--only', choices=[case.__name__ for case in cases])
    parser.add_argument('command', nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if args.command[:1] == ['--']:
        args.command.pop(0)
    if args.target == 'php' and (not args.php_source or args.command):
        parser.error('provide --php-source PATH only for php')
    if args.target == 'command' and not args.command:
        parser.error('provide -- CMD ...')
    keys = credentials()
    start = time.monotonic()
    passed = requests = failed = 0
    for case in cases:
        name = case.__name__
        if args.only and args.only != name:
            continue
        try:
            with server(args, keys, name) as client:
                case(client)
                client.privacy()
                requests += client.requests
            print('PASS', name, client.requests, flush=True)
            passed += 1
        except Exception:
            print('FAIL', name, flush=True)
            traceback.print_exc()
            failed += 1
    print(f'{passed} passed, {failed} failed, {requests} requests in passing cases, '
          f'{time.monotonic() - start:.2f}s')
    return int(bool(failed))


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    sys.exit(main())
