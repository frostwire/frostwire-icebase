"""Real log lines, from the files through the watcher to the issues of a running server."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time

from log_ingest import KEY, listing, receiver
sys.path.insert(0, str(Path(__file__).parent / "parity"))
from client import equal

PROGRAM = Path("icebase").resolve()
PRIVATE = ["192.0.2.7", "ada@example.org", "hunter2", "4417", "example.org", "/srv/"]
LOGS = {
    "php.log": """[29-Dec-2026 10:00:00 UTC] PHP Fatal error:  Uncaught Error: Can't mail ada@example.org about order 4417 in /srv/site/theme/mail.php:12
Stack trace:
#0 /srv/site/index.php(3): send('hunter2')
#1 {main}
  thrown in /srv/site/theme/mail.php on line 12
[29-Dec-2026 10:00:01 UTC] PHP Notice:  Undefined variable
""",
    "nginx.log": """2026/12/29 10:00:00 [error] 12#12: *7 connect() failed (111: Connection refused) while connecting to upstream, client: 192.0.2.7, server: example.org, request: "GET /?token=hunter2 HTTP/1.1"
2026/12/29 10:00:00 [error] 12#12: *8 access forbidden by rule, client: 192.0.2.7, server: example.org
""",
    "rust.log": """2026-12-29T10:00:00.000Z ERROR app::index: could not refresh 4417 items: timeout
2026-12-29T10:00:01.000Z  INFO app::index: refreshed
""",
}
EXPECTED = {
    "php / php / error: Uncaught Error: Can't mail {value} about order {number} (theme/mail.php:12)",
    "nginx / nginx / error: connect() failed ({number}: Connection refused) while connecting to upstream",
    "rust / rust / error: could not refresh {number} items: timeout (app::index)",
}


def watcher(folder, port):
    """The watcher speaks HTTPS only. This curl changes nothing but where that ends."""
    curl = folder / "bin" / "curl"
    curl.parent.mkdir()
    curl.write_text(f"""#!{sys.executable}
import os, sys
args = [a.replace("https://errors.example.org/", "http://127.0.0.1:{port}/") for a in sys.argv[1:]]
args[args.index("=https")] = "=http"
os.execv({shutil.which("curl")!r}, ["curl"] + args)
""")
    curl.chmod(0o700)
    env = dict(os.environ, PATH=f"{curl.parent}:{os.environ['PATH']}")
    subprocess.run([PROGRAM, "watch", "init"], cwd=folder, check=True, stdout=subprocess.DEVNULL)
    (folder / "key").write_text(KEY + "\n")
    (folder / "key").chmod(0o600)
    inputs = "".join(f'{{ origin = "{Path(n).stem}", source = "{Path(n).stem}", file = "{n}" }},\n' for n in LOGS)
    (folder / "icewatch.toml").write_text(
        f'platform = "news"\nurl = "https://errors.example.org/"\nkey_file = "key"\ninput = [\n{inputs}]\n')
    for name in LOGS:
        (folder / name).touch()
    return subprocess.Popen([PROGRAM, "watch"], cwd=folder, env=env, stdout=subprocess.DEVNULL)


def main(server, folder):
    with receiver(server) as c:
        watch = watcher(folder, c.port)
        try:
            time.sleep(1)  # the first look only marks the end of each file
            for name, lines in LOGS.items():
                with (folder / name).open("a") as f:
                    f.write(lines)
            end = time.monotonic() + 20
            while len(listing(c)) < len(EXPECTED) and time.monotonic() < end:
                time.sleep(.2)
            time.sleep(1.5)
        finally:
            watch.terminate()
            watch.wait(timeout=5)
        equal({issue["title"] for issue in listing(c)}, EXPECTED)
        stored = str(c.sql("SELECT payload_json FROM reports")) + (folder / ".icewatch/state").read_text()
        equal([word for word in PRIVATE if word in stored], [])


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as server, tempfile.TemporaryDirectory() as folder:
        main(server, Path(folder).resolve())
    print("PASS log journey")
