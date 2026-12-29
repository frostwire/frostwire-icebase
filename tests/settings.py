"""Exercise the installed interface with no file and two unrelated Java apps."""
from argparse import Namespace
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from client import contains, equal
from presence import beat, PATH, RELEASE
from reports import CRASH, STRICT, FRAME
from run import credentials, server
from live_settings import change, visit


JAVA = Path("examples/java.toml")
KEYS = credentials()


def running(*args):
    return server(Namespace(target="command", command=["./icebase", *args]), KEYS, "settings")


def check(path, key=None, command="check-config"):
    env = {k: v for k, v in os.environ.items() if not k.startswith("ICEBASE_")}
    proc = subprocess.run(["./icebase", command, "--config", path], env=env,
                          capture_output=True, timeout=3)
    equal(proc.returncode, int(key is not None), proc.stderr)
    if key:
        contains(proc.stderr.decode(), key, ":")


def malformed(tmp):
    path = tmp / "bad.toml"
    check(path, "config")
    check(tmp, "config")
    path.write_bytes(b'site = "a\\\\user"\r\n')
    check(path)
    base = '[[app]]\nid = "test"\n'
    for key, data in [
        ("site", b'site = true'), ("site", b'site = "x"\nsite = "y"'),
        ("site", b'site = "bad\\ntext"'), ("site", b'site = "' + b'x'*81 + b'"'),
        ("config", b'\xff'), ("config", b'#'*65537), ("port", b'port = "1"'),
        ("port", b'port = 0'), ("port", b'port = 65536'), ("port", b'port = -1'),
        ("mark_size", b'mark_size = "38"'), ("mark_size", b'mark_size = 97'),
        ("site", b'site = "a\0b"'), ("site", b'site = "unterminated'),
        ("password", b'password = "no"'), ("id", b'[[app]]'),
        ("id", (base*2).encode()), ("id", b'[[app]]\nid = "bad/name"'),
        ("app", ''.join(f'[[app]]\nid = "a{i}"\n' for i in range(17)).encode()),
        *[("id", f'[[app]]\nid = "{v}"'.encode()) for v in ("all", "default", "unknown", "other", "a"*33)],
    ]:
        path.write_bytes(data)
        check(path, key)
    for key, value in [
        ("kind", '"phone"'), ("build", 'false'), ("unknown_key", '1'),
        ("packages", '["demo."]'), ("packages", '"a..b."'), ("packages", '"a. a."'),
        ("packages", '"' + ' '.join(f'p{i}.' for i in range(17)) + '"'),
        ("reporters", '"'+'a'*129+'"'), ("field.app_build", '"text:5 Hidden"'),
        ("field.x", '"int:-1 Count"'), ("field.y", '"bool+missing Flag"'),
        ("field.z", '"text:801 Large"'), ("field.x", '"int:100"'),
        ("field.z", '"enum:a,,b Broken"'), ("field.a", '"int:99999999999999999999999999 Huge"'),
        ("field.x", '"enum:a,a Twice"'), ("field.x", '"bool+@uptime_s Missing"'),
        ("field.v", '"bool@abc Flag"'), ("field.a", '"bool A"\nfield.a = "bool B"'),
    ]:
        path.write_text(base + f'{key} = {value}\n')
        check(path, key)
    path.write_text(base + ''.join(f'field.x{i} = "bool Flag"\n' for i in range(17)))
    check(path, "field.x16")
    check(path, "field.x16", "serve")


def frame(cls):
    return dict(FRAME, **{"class": cls})


def defaults():
    with running() as c:
        c.post(CRASH, 400, error="unknown_application")
        c.post(dict(RELEASE, session_id=secrets.token_hex(16)), 400, PATH, "unknown_application")
        assert not c.reports.exists() and not c.metrics.exists()
        frames = [frame(name) for name in ("java.lang.Thread", "javax.swing.JButton",
                  "org.springframework.web.Filter", "io.netty.Channel", "demo.Work")]
        c.report(dict(CRASH, platform="app", stack_frames=frames))
        c.report(dict(STRICT, platform="app", stack_frames=frames))
        c.report(dict(CRASH, platform="app", queue_depth=1), False)
        issues = c.tool("list_issues")["issues"]
        equal(len(issues), 2)
        for issue in issues:
            contains(issue["title"], "Work.run")
        beat(c, platform="app")
        c.login()
        contains(c.page(), "Icebase", "Application", "1</strong> active")


def applications():
    check(JAVA)
    with running("serve", "--config", str(JAVA)) as c:
        api = dict(CRASH, platform="ledger", queue_depth=500, batch=False)
        stack = [frame("example.ledger.Probe"), frame("example.shared.Book")]
        fp = c.report(dict(api, stack_frames=[frame("lib.A")] + stack))
        equal(c.report(dict(api, stack_frames=[frame("lib.B")] + stack)), fp)
        moved = [frame("example.ledger.Probe"), dict(frame("example.shared.Book"), line=FRAME["line"]+7)]
        equal(c.report(dict(api, app_build="12", stack_frames=moved)), fp)
        for changes in [dict(queue_depth=True), dict(queue_depth=501), dict(batch=1),
                        dict(app_build="r2"), dict(palette="dark")]:
            c.report(api | changes, False)
        c.report(dict(STRICT, platform="ledger", violation_class="sampling:Pause"), dropped=True)
        c.report(dict(STRICT, platform="ledger", violation_class="idle:Pause"))
        equal(c.tool("list_issues", product="ledger", status="ignored")["total"], 1)
        contains(c.tool("get_issue", fingerprint=fp), "Failure in Book.run", "Queue depth: 500", "Batch mode: no")
        swing = dict(STRICT, platform="canvas", palette="dark", app_build="r2",
                     stack_frames=[frame("javax.swing.JPanel"), frame("example.canvas.Brush")])
        other = c.report(swing)
        c.report(swing | dict(palette="red"), False)
        c.tool("set_issue_status", fingerprints=[other], status="closed")
        equal(c.report(swing | dict(app_build="r3")), other)
        item, = c.tool("list_issues", product="canvas", build="r3")["issues"]
        contains(item["title"], "Brush.run")
        equal(item["occurrences"], 2)
        tools = c.rpc("tools/list")["tools"]
        contains(tools[0]["inputSchema"]["properties"]["product"]["description"], "Paper Ledger", "Kite Canvas")
        contains(tools[-1]["description"], "2.1")
        props = tools[-1]["inputSchema"]["properties"]
        equal(props["product"]["enum"], ["ledger", "canvas"])
        equal(props["product"]["default"], "ledger")
        beat(c, platform="ledger", app_version="2.1", stall_reports=1)
        beat(c, platform="canvas", app_build="r3", stall_reports=0)
        first = c.tool("release_metrics", product="ledger")
        equal(first["edt_stall_free_percent"], 0)
        equal(first["releases"][0]["release"], "2.1 (11)")
        second = c.tool("release_metrics", product="canvas")
        equal(second["edt_stall_free_percent"], 100)
        equal(second["releases"][0]["release"], "1.2")
        c.login()
        contains(c.page(), "Paper Kite", "Paper Ledger", "Kite Canvas", "Book.run", "2.1 and later")
        contains(c.page("?product=canvas"), "Brush.run", "EDT stall-free", "1</strong> active")
        contains(c.page("?product=canvas&issue="+other), "Palette", "dark")
        c.count()


def escaping(tmp):
    path = tmp / "markup.toml"
    text = '<tag>&"PRODUCTS|metrics_help|'
    path.write_text(f'site = {json.dumps(text)}\nproduct_help = {json.dumps(text)}\n'
                    f'[[app]]\nid = "toy"\nname = {json.dumps(text)}\n'
                    f'field.x = {json.dumps("text:32 "+text)}\nfreeze_since = "1"\n')
    with running("--config", str(path)) as c:
        fp = c.report(dict(CRASH, platform="toy", x="<raw>"))
        contains(c.rpc("initialize")["instructions"], text)
        schema = c.rpc("tools/list")["tools"][0]["inputSchema"]
        equal(schema["properties"]["product"]["description"], text)
        contains(c.tool("get_issue", fingerprint=fp), text+": <raw>")
        beat(c, platform="toy")
        c.login()
        for page in [c.page(), c.page("?issue="+fp)]:
            assert "<tag>" not in page.lower() and "<raw>" not in page
            contains(page, "&lt;tag&gt;&amp;&quot;")


def neutral_source():
    # The example is the single source of product vocabulary, even for this guard.
    sample = Path("examples/frostwire.toml").read_text().lower()
    forbidden = set(re.findall(r'^(?:short_name|freeze_since|ignore_tags) = "([^"]+)"', sample, re.M))
    forbidden.update(re.findall(r'^field\.(\w+)', sample, re.M))
    for names in re.findall(r'^(?:packages|reporters) = "([^"]+)"', sample, re.M):
        forbidden.update(name.rstrip(".:").split(".")[-1] for name in names.split())
    assert len(forbidden) >= 16
    # Icebase's own project page, in one place. It is not a setting of the example.
    support = "https://www.frostwire.com/give"
    assert Path("src/commands.blood").read_text().count(support) == 1
    for path in [*Path(".").rglob("*.blood"), *Path("c").glob("*.[ch]"), JAVA]:
        source = path.read_text().replace(support, "").lower()
        for word in forbidden:
            if len(word) <= 2:
                assert not re.search(r"\b"+re.escape(word)+r"\b", source), (path, word)
            else:
                assert word not in source, (path, word)


neutral_source()
with running("--config", JAVA) as c:
    c.login()
    page = visit(c, "/settings?view=server")
    contains(page, "Paper Kite", "icebase.toml", "environment")
    assert "current_password" not in page
    for action in ["token", "password", "site"]:
        change(c, action, 403)
    change(c, "add", id="third")
    c.post(dict(CRASH, platform="third"))
    c.post(dict(CRASH, platform="ledger"))
    assert c.sql("SELECT change FROM settings_audit") == [("add app third",)]
with tempfile.TemporaryDirectory() as folder:
    malformed(Path(folder))
    escaping(Path(folder))
defaults()
applications()
print("PASS settings")
