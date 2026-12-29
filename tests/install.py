"""All privileged operations are confined to a private prefix and recorded."""
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import http.client
import json
import os
import pty
import select
from pathlib import Path
import secrets
import socket
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
import time

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from reports import CRASH
from client import Client
from presence import beat
from live_settings import change

FAKE = """#!/bin/sh
set -eu
name=${0##*/}
echo "$name $*" >> actions
test ! -f "fail-$name-$1" || exit 1
case "$name:$1" in
useradd:*) touch account;;
userdel:*) rm -f account;;
systemctl:is-active) test -f active;;
systemctl:is-enabled) test -f enabled;;
systemctl:enable) touch enabled;;
systemctl:disable) rm -f enabled;;
systemctl:start|systemctl:restart) touch active;;
systemctl:stop) rm -f active;;
esac
"""


def init(folder):
    global root, env, conf, data, unit, site, keys, log
    root = Path(folder).resolve()
    tools = root / "bin"
    tools.mkdir()
    for name in ("useradd", "userdel", "chown", "systemctl", "nginx"):
        path = tools / name
        path.write_text(FAKE)
        path.chmod(0o700)
    env = dict(os.environ, PATH=str(tools)+":"+os.environ["PATH"])
    conf = root / "etc/icebase/icebase.toml"
    keys = conf.with_name("icebase.env")
    data = root / "var/lib/icebase"
    unit = root / "etc/systemd/system/icebase.service"
    site = root / "etc/nginx/conf.d/icebase.conf"
    log = root / "actions"


def run(cmd, *args, fail=False):
    p = subprocess.run(["./icebase", cmd, "--root", root, *args], env=env, stdin=subprocess.DEVNULL,
                       capture_output=True, text=True, timeout=15)
    assert p.returncode == int(fail), (cmd, p.returncode, p.stderr)
    return p.stdout, p.stderr


def files():
    return {p: (p.stat().st_mtime_ns, p.read_bytes()) for p in root.rglob("*") if p.is_file()}


def values(path):
    return dict(line.split("=", 1) for line in path.read_text().splitlines())


def permissions(path):
    assert path.stat().st_mode & 0o777 == 0o600


DOMAIN = ("--domain", "icebase.example.com")
ARGS = (*DOMAIN, "--app", "My App=com.example.", "--kind", "desktop", "--app", "Desk=org.example.")


def failures():
    start = files()
    for args in [("--app", "x=bad\nkey"), ("--domain", "x.example;id"), ("--domain", "../bad"),
                 ("--domain", "a..b"), ("--domain", "a"*64+".com"), ("--app", "x=\""),
                 ("--kind", "bogus", "--app", "App="), ("--password", "forbidden"), ("--root", "/")]:
        out, err = run("setup", *args, fail=True)
        assert "forbidden" not in out+err
    assert files() == start
    (root / "etc").symlink_to(root / "bin")
    run("setup", fail=True)
    (root / "etc").unlink()
    assert files() == start
    for name in ["nginx--t", "systemctl-start", "systemctl-enable", "chown--h", "systemctl-reload"]:
        flag = root / ("fail-"+name)
        flag.touch()
        out, err = run("setup", *ARGS, fail=True)
        assert not out and "password:" not in err.lower()
        assert not any(p.exists() for p in [root/"etc", root/"var", root/"usr", root/"account", root/"enabled"])
        if name == "nginx--t":
            assert "reload nginx" not in log.read_text()
        flag.unlink()
        log.unlink()
    site.parent.mkdir(parents=True)
    site.write_text("other")
    run("setup", *ARGS, fail=True)
    assert site.read_text()=="other" and not log.exists()


def install():
    start = files()
    out, err = run("setup", "--dry-run", *ARGS)
    assert not out and files() == start
    for path in [site, conf, keys, data, unit, root/"usr/local/bin/icebase", conf.with_name("installed")]:
        assert str(path.relative_to(root)) in err
    out, err = run("setup", *ARGS)
    password, token = [s.split(": ")[1] for s in out.splitlines()]
    old = values(keys)
    assert hashlib.sha256(token.encode()).hexdigest() == old["ICEBASE_MCP_TOKEN_SHA256"]
    assert base64.b64decode(old["ICEBASE_ADMIN_PASSWORD_HASH"]).startswith(b"$2b$")
    heartbeat = old["ICEBASE_PRESENCE_HASH_KEY_B64"]
    assert len(base64.b64decode(heartbeat)) == 32 and heartbeat not in out
    permissions(keys)
    assert "proxy_pass_request_headers off" in site.read_text()
    for header in ("X-Map-App","X-Map-Offset"):
        assert "proxy_set_header "+header in site.read_text()
    assert log.read_text().index("nginx -t") < log.read_text().index("reload nginx")
    assert "certbot --nginx -d icebase.example.com" in err
    before = files()
    assert not run("setup", "--yes", *ARGS)[0]
    assert not run("setup")[0]
    assert not run("setup","--update","--yes")[0]
    assert files() == before
    failure = root / "fail-systemctl-restart"
    failure.touch()
    assert not run("token", fail=True)[0]
    failure.unlink()
    assert values(keys) == old
    newpass = run("password", "--yes")[0].strip().split(": ")[1]
    assert newpass != password
    current = values(keys)
    assert [k for k in current if current[k]!=old[k]] == ["ICEBASE_ADMIN_PASSWORD_HASH"]
    newtoken = run("token")[0].strip().split(": ")[1]
    assert newtoken != token and values(keys)["ICEBASE_PRESENCE_HASH_KEY_B64"] == heartbeat
    config = run("mcp-config")[0]
    assert "https://icebase.example.com/mcp" in config
    for value in [password, token, newpass, newtoken, heartbeat]:
        assert value not in err+config
        for path, (_, raw) in files().items():
            if path != keys or value != heartbeat:
                assert value.encode() not in raw, path


    return newpass, newtoken


def live(password, token):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    conf.write_text(f"port = {port}\n"+conf.read_text())
    original = conf.read_bytes()
    run("setup", "--yes")
    assert conf.read_bytes()==original
    run("doctor", fail=True)
    server = subprocess.Popen(["./icebase","serve","--config",conf],
                              env=dict(env, ICEBASE_DATA_DIR=str(data), **values(keys)))
    db = data / "icebase.sqlite3"

    def send(i):
        request = dict(CRASH, platform="my-app", report_nonce=secrets.token_hex(16))
        client = http.client.HTTPConnection("127.0.0.1",port,timeout=4)
        client.request("POST","/",json.dumps(request),{"Content-Type":"application/json"})
        assert client.getresponse().status == 202
        client.close()

    try:
        for _ in range(100):
            try:
                send(0)
                break
            except ConnectionError:  # A stopped server can still accept and reset for a moment.
                time.sleep(.02)
        assert db.exists()
        c = Client(data,port,password,None,token,None)
        c.login()
        assert c.rpc("initialize")["serverInfo"]["name"]=="icebase"
        beat(c,platform="my-app")
        c.privacy()
        def dump():
            with sqlite3.connect(db) as conn:
                return list(conn.iterdump())
        initial = dump()
        run("doctor")
        assert dump() == initial
        keys.chmod(0o644)
        _, error = run("doctor",fail=True)
        assert "FAIL" in error and "chmod 600" in error and "rolled back" in error
        keys.chmod(0o600)
        flag = root / "fail-nginx--t"
        flag.touch()
        assert "nginx -t" in run("doctor",fail=True)[1]
        flag.unlink()
        with ThreadPoolExecutor(1) as pool:
            task = pool.submit(lambda: list(map(send, range(100))))
            run("backup", "copy.tar")
            task.result()
        archive = root / "copy.tar"
        permissions(archive)
        raw = archive.read_bytes()
        run("backup", "copy.tar", fail=True)
        assert archive.read_bytes() == raw
        (root/"link").symlink_to(archive)
        run("backup","link",fail=True)
        run("backup","../escape",fail=True)
        with tarfile.open(archive) as tar:
            assert tar.getnames() == [db.name,"release-metrics.sqlite3"]
            for entry in tar:
                assert entry.mode == 0o600
                dest = root / entry.name
                dest.write_bytes(tar.extractfile(entry).read())
                with sqlite3.connect(dest) as restored:
                    assert restored.execute("pragma integrity_check").fetchone()==("ok",)
                    if entry.name==db.name:
                        count = restored.execute("select count(*) from reports").fetchone()[0]
                        assert 1<=count<=101
                        assert restored.execute("select sum(occurrence_count) from issues").fetchone()==(count,)
                    else:
                        assert restored.execute("select count(*) from session_hours").fetchone()==(1,)
    finally:
        server.terminate()
        server.wait(timeout=5)
    c.connection.close()
    for name in (db.name,"release-metrics.sqlite3"):
        (root/name).replace(data/name)
        (data/name).chmod(0o600)
    server = subprocess.Popen(["./icebase","serve","--config",conf],
                              env=dict(env, ICEBASE_DATA_DIR=str(data), **values(keys)))
    try:
        for _ in range(100):
            try:
                c.login()
                break
            except ConnectionError:  # A stopped server can still accept and reset for a moment.
                time.sleep(.02)
        else:
            raise AssertionError("restore did not start")
        assert c.sql("select count(*) from reports")==[(count,)]
        run("doctor")
        conf.write_text(f"port = {port}\n")
        # Restart with no file apps. The probe must follow the live dashboard.
        server.terminate()
        server.wait(timeout=5)
        c.connection.close()
        server = subprocess.Popen(["./icebase","serve","--config",conf],
                                  env=dict(env, ICEBASE_DATA_DIR=str(data), **values(keys)))
        for _ in range(100):
            try:
                c.login()
                break
            except ConnectionError:
                time.sleep(.02)
        change(c, "add", id="worker", kind="native")
        initial = dump()
        run("doctor")
        assert dump() == initial
    finally:
        server.terminate()
        server.wait(timeout=5)
    site.write_text(site.read_text()+"# custom\n")
    run("uninstall")
    assert site.exists() and conf.exists() and db.exists() and not unit.exists()
    (data / "extra").touch()
    run("uninstall","--purge")
    assert conf.exists() and site.exists() and not db.exists() and (data/"extra").exists()


def terminal():
    secret = secrets.token_hex(16).encode()
    for answer in [b"no", b"yes"]:
        master, slave = pty.openpty()
        proc = subprocess.Popen(["./icebase", "setup", "--root", root], env=env,
                                stdin=slave, stdout=slave, stderr=slave)
        output = b""
        try:
            for prompt, response in [(b"Application name",b"Tool"),(b"Platform",b"native"),
                                     (b"Package prefixes",b"example::"),(b"Application name",b""),
                                     (b"Domain",b""),(b"Dashboard password",secret),(b"yes/no",answer)]:
                while prompt not in output:
                    assert select.select([master],[],[],5)[0], prompt
                    output += os.read(master,4096)
                assert secret not in output and secret.decode() not in proc.args
                output = output.split(prompt,1)[1]
                os.write(master,response+b"\n")
            assert proc.wait(timeout=8)==0
            while select.select([master],[],[],0)[0]:
                output += os.read(master,4096)
            assert secret not in output
            assert conf.exists()==(answer==b"yes")
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
            os.close(master)
            os.close(slave)
    assert b"MCP token:" in output and b"Dashboard password:" not in output
    assert all(secret not in raw for _,raw in files().values())


with tempfile.TemporaryDirectory() as folder:
    init(folder)
    terminal()
with tempfile.TemporaryDirectory() as folder:
    init(folder)
    failures()
with tempfile.TemporaryDirectory() as folder:
    init(folder)
    live(*install())
with tempfile.TemporaryDirectory() as folder:
    init(folder)
    run("setup","--yes")
    before = values(keys)
    run("setup", "--yes", "--app", "New=org.example.")
    assert values(keys)==before and 'id = "app"' in conf.read_text() and 'id = "new"' in conf.read_text()
    run("setup","--yes",*DOMAIN)
    flag = root / "fail-nginx--t"
    flag.touch()
    run("uninstall",fail=True)
    flag.unlink()
    assert unit.exists() and site.exists() and (root/"active").exists() and (root/"enabled").exists()
    run("uninstall","--purge")
    assert not any(p.exists() for p in (data,conf,keys,unit,root/"account"))
# install.sh with a pretended download: it takes the program of this computer, and never a damaged one.
for system, machine, name in (("Linux","x86_64","linux-x86_64"),("Linux","aarch64","linux-aarch64"),
                              ("Darwin","arm64","macos-arm64"),("Darwin","x86_64","macos-x86_64")):
    with tempfile.TemporaryDirectory() as folder:
        tools = Path(folder)
        program = tools/"icebase"
        program.write_text('#!/bin/sh\necho "ran $*"\n')
        archive = tools/f"icebase-{name}.tar.gz"
        with tarfile.open(archive,"w:gz") as tar: tar.add(program,"icebase")
        line = f"{hashlib.sha256(archive.read_bytes()).hexdigest()}  {archive.name}\n"
        (tools/"SHA256SUMS.txt").write_text(f"{'0'*64}  other-{archive.name}\n"+line)
        check = """import hashlib,sys;want,name=open(sys.argv[1]).read().split();sys.exit(want!=hashlib.sha256(open(name,"rb").read()).hexdigest())"""
        for tool, script in {"uname": f'test "$1" = -m && echo {machine} || echo {system}', "curl": 'cp "$FILES/${2##*/}" "$4"',
                "sha256sum": f"""exec "$PYTHON" -c '{check}' "$2\"""", "shasum": f"""exec "$PYTHON" -c '{check}' "$4\""""}.items():
            (tools/tool).write_text("#!/bin/sh\n"+script+"\n")
            (tools/tool).chmod(0o755)
        def download():
            return subprocess.run(["/bin/sh","install.sh","--yes"],capture_output=True,text=True,start_new_session=True,
                env={"PATH":f"{folder}:/usr/bin:/bin","FILES":folder,"PYTHON":sys.executable,"HOME":folder})
        installed = tools/".local/bin/icebase"
        done = download()
        assert done.returncode==0, done
        if system=="Linux": assert done.stdout=="ran setup --yes\n" and not installed.exists(), done
        else: assert "icebase run" in done.stdout and installed.stat().st_mode & 0o777==0o755, done
        installed.unlink(missing_ok=True)
        for damage in (lambda: archive.write_bytes(archive.read_bytes()+b"#"), lambda: (tools/"SHA256SUMS.txt").write_text("")):
            damage()
            done = download()
            assert done.returncode and "ran" not in done.stdout and not installed.exists(), done
print("PASS installation lifecycle")
