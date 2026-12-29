"""Only private fixtures and local substitutes for the two helpers."""
import hashlib
import itertools
import json
import os
import select
import shutil
import string
from pathlib import Path
import subprocess
import sys
import tempfile
import time

PROGRAM = Path("icebase").resolve()
STATE = Path(".icewatch/state")
CONFIG = Path("icewatch.toml")
KEY = Path("news.key")
LOG = Path("example.log")
CALLS = Path("calls")


def run(*args, ok=True):
    result = subprocess.run([PROGRAM, *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            timeout=10)
    if KEY.is_file() and KEY.stat().st_size:
        assert KEY.read_bytes().strip() not in result.stdout
    assert (result.returncode == 0) == ok, (args, result.stdout)
    return result.stdout


def until(condition):
    end = time.monotonic() + 10
    while not condition():
        assert worker.poll() is None and time.monotonic() < end
        time.sleep(.05)


def start():
    global worker
    worker = subprocess.Popen([PROGRAM, "watch"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


def crash():
    worker.kill()
    out = worker.communicate(timeout=3)[0]
    assert KEY.read_bytes().strip() not in out and b"private" not in out


def state():
    return json.loads(STATE.read_bytes())


def calls():
    return [json.loads(line) for line in CALLS.read_text().splitlines()] if CALLS.exists() else []


def helper(name, source):
    path = Path(name)
    path.write_text(f"#!{sys.executable}\nfrom pathlib import Path\nimport sys, os, time, json\n" + source)
    path.chmod(0o700)


def setup():
    server = Path("server.toml")
    server.write_text('[[app]]\nid = "demo"\n')
    add = ["logs", "add", "news", "--key-out", KEY, "--config", server]
    KEY.symlink_to(server)
    run(*add, ok=False)
    KEY.unlink()
    run(*add)
    key = KEY.read_bytes().strip()
    assert len(key) == 64 and KEY.stat().st_mode & 0o777 == 0o600
    assert hashlib.sha256(key).hexdigest() in server.read_text() and key not in server.read_bytes()
    run(*add, ok=False)
    run("check-config", "--config", server)
    run("watch", "init")
    run("watch", "init", ok=False)
    assert STATE.parent.stat().st_mode & 0o777 == 0o700
    assert CONFIG.stat().st_mode & 0o777 == 0o600
    helper("curl", r"""
args = sys.argv[1:]
key = Path("news.key").read_text().strip()
assert key not in repr(args) and key not in repr(os.environ)
assert sys.stdin.read() == "Authorization: Bearer " + key + "\n"
assert args[0] == "-q" and "--proto" in args and "=https" in args
assert not set(args).intersection(["-k","-L","--insecure","--location"])
body = args[args.index("--data-raw")+1]
assert "private" not in body and key not in body
assert json.loads(body) == json.loads(Path(".icewatch/state").read_text())["queue"][0]
with open("calls","a") as f:
    print(json.dumps([time.monotonic(), body]),file=f)
if Path("during_reply").exists():
    Path(".icewatch/state").chmod(0o644)
elif not Path("accept").exists():
    sys.exit(60)
print('{"accepted":true}202',end="")
""")


def configure(inputs):
    CONFIG.write_text('platform = "news"\nurl = "https://errors.example.org/"\n'
                      'key_file = "news.key"\ninput = [\n' + inputs + '\n]\n')


FILE = '{ origin = "web", source = "text", file = "example.log" },'


def checks():
    configure(FILE)
    LOG.symlink_to(KEY)
    run("watch", "--check", ok=False)
    LOG.unlink()
    os.mkfifo(LOG)
    run("watch", "--check", ok=False)
    LOG.unlink()
    LOG.write_text("ERROR old\n" * 25 + "ERROR password=private\n")
    KEY.chmod(0o644)
    run("watch", "--check", ok=False)
    KEY.chmod(0o600)
    KEY.rename("safe")
    KEY.symlink_to("safe")
    run("watch", "--check", ok=False)
    KEY.unlink()
    Path("safe").rename(KEY)
    Path("unsafe").mkdir()
    Path("unsafe").chmod(0o777)
    Path("unsafe/example.log").touch()
    for parent in ["unsafe", "linked"]:
        if parent == "linked":
            Path("linked").symlink_to(".", target_is_directory=True)
        configure(FILE.replace("example.log", f"{parent}/example.log"))
        run("watch", "--check", ok=False)
    configure(FILE * 2)
    run("watch", "--check", ok=False)
    configure("".join(FILE.replace("web", f"web{i}") for i in range(65)))
    run("watch", "--check", ok=False)
    configure(FILE)
    original = CONFIG.read_text()
    CONFIG.write_text(original.replace("https:", "http:"))
    run("watch", "--check", ok=False)
    CONFIG.write_text(original)
    before = {p: p.stat().st_mtime_ns for p in Path(".").rglob("*")}
    preview = run("watch", "--check")
    assert before == {p: p.stat().st_mtime_ns for p in Path(".").rglob("*")}
    assert b"private" not in preview and b"web" in preview
    configure(FILE.replace('file =', 'words = "no", ignore = ["old"], file ='))
    masked = run("watch", "--check")
    assert b"ignored " in masked and b"template" not in masked and b"old" not in masked
    configure(FILE)
    return preview


def delivery():
    start()
    until(lambda: STATE.exists() and state()["positions"])
    assert not calls()
    with LOG.open("a") as f:
        f.write("ERROR broken password=private\n" * 3)
    until(lambda: calls())
    first = calls()[0][1]
    assert json.loads(first)["count"] == 3
    for n in (2, 4):
        with LOG.open("a") as f:
            f.write("ERROR broken password=private\n" * n)
        until(lambda: len(state()["queue"]) == 2 and state()["queue"][1]["count"] == n + (2 if n == 4 else 0))
    crash()
    assert b"private" not in STATE.read_bytes() and STATE.stat().st_mode & 0o777 == 0o600
    before = STATE.read_bytes()
    run("watch", "--check")
    assert STATE.read_bytes() == before
    Path("accept").touch()
    start()
    until(lambda: not state()["queue"])
    crash()
    assert all(body == first for _, body in calls()[:-1])
    assert json.loads(calls()[-1][1])["count"] == 6
    assert all(b[0] - a[0] >= .95 for a,b in zip(calls(), calls()[1:])), [row[0] for row in calls()]


def reply_crash():
    Path("during_reply").touch()
    start()
    with LOG.open("a") as f:
        f.write("ERROR replay\n")
    until(lambda: STATE.stat().st_mode & 0o777 == 0o644)
    until(lambda: select.select([worker.stdout],[],[],.1)[0] and b"checkpoint failed" in worker.stdout.readline())
    crash()
    assert state()["flight"] and state()["queue"][0] == json.loads(calls()[-1][1])
    Path("during_reply").unlink()
    STATE.chmod(0o600)
    start()
    until(lambda: not state()["queue"])
    crash()
    assert calls()[-1][1] == calls()[-2][1]


def rotation():
    Path("accept").unlink()
    LOG.rename("example.log.1")
    with open("example.log.1", "a") as f:
        f.write("ERROR oldtail\n")
    LOG.write_text("ERROR newhead\n" + "x" * 100 + "\n")
    start()
    until(lambda: len(state()["queue"]) == 2)
    LOG.write_text("ERROR short\n")
    until(lambda: len(state()["queue"]) == 3)
    with LOG.open("ab") as f:
        f.write(b"ERROR " + b"x"*2000000)
    time.sleep(.5)
    assert len(state()["queue"]) == 3
    with LOG.open("a") as f:
        f.write("\nERROR next\n")
    until(lambda: len(state()["queue"]) == 5)
    crash()
    LOG.rename("example.log.gz")
    LOG.write_text("ERROR recovered\n")
    assert b"gaps=1" in run("watch", "--check")
    start()
    until(lambda: len(state()["queue"]) == 6)
    crash()
    assert state()["positions"][0]["gaps"] == 1


def frames():
    boundary = LOG.stat().st_size
    with LOG.open("a") as f:
        f.write("Traceback (most recent call last):\n" + "  detail\n" * 98)
    start()
    until(lambda: b"readable" in worker.stdout.readline())
    time.sleep(.2)
    crash()
    assert state()["positions"][0]["offset"] == boundary
    with LOG.open("a") as f:
        f.write("ValueError: final\n")
        f.write("Traceback (most recent call last):\n" + "  detail\n" * 101 + "ValueError: excluded\n")
    start()
    until(lambda: state()["positions"][0]["offset"] == LOG.stat().st_size)
    assert state()["positions"][0]["lost"] == 2
    assert b"excluded" not in STATE.read_bytes()
    assert b"final" in STATE.read_bytes()
    LOG.rename("example.log.2")
    with open("example.log.2", "a") as f:
        f.write("ERROR afterrename\n")
    LOG.write_text("ERROR replacement\n")
    until(lambda: b"replacement" in STATE.read_bytes())
    crash()
    assert b"afterrename" in STATE.read_bytes()


def checkpoint_failure():
    before = STATE.stat().st_ino
    start()
    until(lambda: STATE.stat().st_ino != before)
    run("watch", ok=False)
    saved = STATE.read_bytes()
    STATE.chmod(0o644)
    with LOG.open("a") as f:
        f.write("ERROR retry\n")
    until(lambda: select.select([worker.stdout],[],[],.1)[0] and b"checkpoint failed" in worker.stdout.readline())
    crash()
    assert STATE.read_bytes() == saved
    STATE.rename("previous")
    STATE.symlink_to("../previous")
    run("watch", "--check", ok=False)
    STATE.unlink()
    Path("previous").rename(STATE)
    STATE.chmod(0o600)
    start()
    until(lambda: state()["queue"][-1].get("template") == "retry")
    crash()
    assert state()["queue"][-1]["count"] == 1


def limits():
    # Existing queues may span many minute windows.
    snap = state()
    snap["queue"] = []
    snap["groups"] = []
    snap["flight"] = False
    snap["last"] = 0
    for p in snap["positions"]:
        p["lost"] = p["pending"] = 0
    STATE.write_text(json.dumps(snap, separators=(",", ":")))
    words = ["failure " + "".join(pair) for pair in itertools.islice(
        itertools.product(string.ascii_lowercase, repeat=2), 201)]
    with LOG.open("a") as f:
        f.writelines("ERROR " + word + "\n" for word in words)
    start()
    until(lambda: state()["positions"][0]["lost"] == 1)
    crash()
    snap = state()
    assert len(snap["queue"]) == 201
    assert snap["queue"][-1]["template"] == "Watcher left out {number} errors"
    batch = snap["queue"][0]
    snap["groups"] = [f"{n:064x}" for n in range(200)]
    snap["minute"] = int(time.time()) // 60
    snap["queue"] = [dict(batch, batch_id=f"{n:032x}", count=1000000) for n in range(1000)]
    snap["queue"][-1]["count"] = 999999
    STATE.write_text(json.dumps(snap, separators=(",", ":")))
    with LOG.open("a") as f:
        f.write(f"ERROR {words[0]}\n" + "ERROR spill\n" * 2)
    start()
    until(lambda: state()["positions"][0]["pending"] == 2)
    assert len(state()["queue"]) == 1000 and state()["queue"][-1]["count"] == 1000000
    Path("accept").touch()
    until(lambda: state()["queue"][-1].get("template") == "Watcher left out {number} errors")
    crash()
    assert state()["queue"][-1]["count"] == 2
    Path("accept").unlink()
    snap = state()
    snap["queue"] = []
    snap["flight"] = False
    snap["positions"][0].update(pending=1000003, lost=1000003)
    STATE.write_text(json.dumps(snap, separators=(",", ":")))
    start()
    until(lambda: len(state()["queue"]) == 2)
    crash()
    assert [b["count"] for b in state()["queue"]] == [1000000, 3]
    assert state()["queue"][0]["batch_id"] != state()["queue"][1]["batch_id"]
    STATE.write_bytes(b"x" * (4194304 + 1))
    run("watch", "--check", ok=False)
    snap["positions"][0].update(pending=0)
    STATE.write_text(json.dumps(snap, separators=(",", ":")))


def journal():
    configure('{ origin = "jobs", source = "journal", unit = "example.service" },')
    helper("journalctl", r"""
args = sys.argv[1:]
assert "--unit=example.service" in args and "--output=json" in args
rows = Path("records").read_text().splitlines()
if "--lines=1" in args:
    rows = rows[-1:]
for arg in args:
    if arg.startswith(("--cursor=", "--after-cursor=")):
        cursor = arg.split("=",1)[1]
        if cursor in rows:
            rows = rows[rows.index(cursor)+int(arg.startswith("--after")):]
for row in rows:
    print(json.dumps({"__CURSOR":row,"PRIORITY":"3","MESSAGE":"job failed"}),flush=True)
""")
    records = Path("records")
    records.write_text("a\n")
    start()
    until(lambda: state()["positions"][-1]["cursor"] == "a")
    crash()
    records.write_text("b\nc\n")
    before = STATE.read_bytes()
    assert b"gaps=1" in run("watch", "--check")
    assert STATE.read_bytes() == before
    start()
    until(lambda: state()["positions"][-1]["cursor"] == "c")
    crash()
    assert state()["positions"][-1]["gaps"] == 1
    assert state()["queue"][-1]["count"] == 2


def select_parser():
    global PROGRAM
    configure(FILE)
    LOG.touch()
    result = subprocess.run([PROGRAM, "watch", "--check"], capture_output=True, timeout=5)
    LOG.unlink()
    if b"log parser unavailable" not in result.stderr:
        result.check_returncode()
        return True
    compiler = os.environ.get("BLOOD") or shutil.which("blood") or (
        Path.home() / ".local/share/blood/0.0.25/blood")
    if not Path(compiler).is_file():
        print("Parser absent and no compiler for the synthetic parser fixture")
        return False
    fixture = Path.cwd() / "fixture"
    print("Testing watcher with the synthetic parser")
    subprocess.run([compiler, "build", "watch_fixture.main", "--release", "--frozen",
                    "-o", fixture], cwd=PROGRAM.parent, check=True)
    PROGRAM = fixture
    return True


def main():
    if os.geteuid() == 0:
        run("watch", "init", ok=False)
        return
    setup()
    if not select_parser():
        return
    os.environ["PATH"] = str(Path.cwd())
    preview = checks()
    assert preview.count(b'"report_type"') == 20
    delivery()
    reply_crash()
    rotation()
    frames()
    checkpoint_failure()
    limits()
    journal()


with tempfile.TemporaryDirectory() as folder:
    os.chdir(Path(folder).resolve())
    worker = None
    try:
        main()
    finally:
        if worker and worker.poll() is None:
            crash()
