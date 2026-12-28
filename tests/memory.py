"""Sample the same server before and after the reports module."""
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from client import Client, HOST
from reports import CASES
from run import credentials


def rss(pid):
    return int(subprocess.check_output(['ps', '-o', 'rss=', '-p', str(pid)]))


with tempfile.TemporaryDirectory() as root:
    data = Path(root).resolve() / 'data'
    data.mkdir()
    with socket.socket() as sock:
        sock.bind((HOST, 0))
        port = sock.getsockname()[1]
    client = Client(data, port, *credentials())
    env = dict(ICEBASE_PORT=str(port), ICEBASE_DATA_DIR=str(data), ICEBASE_CLOCK_FILE=str(client.clock))
    with subprocess.Popen(['./icebase', '--config', 'examples/frostwire.toml'], env=env) as proc:
        try:
            for attempt in range(160):
                try:
                    socket.create_connection((HOST, port), .2).close()
                    break
                except OSError:
                    time.sleep(.05)
            print('Idle RSS (KiB)', rss(proc.pid))
            for case in CASES:
                case(client)
                if case.__name__ == 'transport':
                    client.saved = client.sql('SELECT count(*) FROM reports')[0][0]
            print('After reports RSS (KiB)', rss(proc.pid), 'requests', client.requests)
            client.privacy()
        finally:
            proc.terminate()
