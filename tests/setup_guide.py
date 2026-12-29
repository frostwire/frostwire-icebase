"""Follow the links and compare the actual code blocks with the setup projects."""
import json
import os
import re
import subprocess
import tempfile
from argparse import Namespace
from html import unescape
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from live_settings import change, visit
from reports import CRASH, FRAME
from run import credentials, server

sys.path.insert(0, "tools")
from guide import APPS, BUILDS, OUTPUT, generated, snippets


def display(c, page):
    css = visit(c, "/settings.css")
    assert "width=device-width" in page and "overflow-wrap: anywhere" in css
    assert "prefers-color-scheme: dark" in css and "color-scheme: dark" in css
    # Optional browser pass on a static copy of the authenticated response.
    chrome = os.getenv("GUIDE_CHROME")
    if not chrome:
        return
    with tempfile.TemporaryDirectory() as tmp:
        file = Path(tmp) / "guide.html"
        styles = visit(c, "/admin.css") + css
        local = re.sub(r'<link [^>]+>', '', page).replace("</head>", f"<style>{styles}</style></head>")
        file.write_text(local + """<script>
          const root = document.documentElement;
          const fits = root.scrollWidth <= 360 && [...document.querySelectorAll('.panel, pre')]
            .every(el => el.scrollWidth <= el.clientWidth);
          document.title = [fits, innerWidth, getComputedStyle(root).colorScheme].join('/');
        </script>""")
        args = [chrome, "--headless", "--disable-gpu", "--no-first-run", "--user-data-dir="+tmp,
                "--window-size=360,800", "--force-dark-mode", "--blink-settings=preferredColorScheme=0", "--dump-dom", file.as_uri()]
        dom = subprocess.check_output(args, timeout=20, text=True)
        assert "<title>true/360/dark</title>" in dom, re.search("<title>.*?</title>", dom)[0]


def check_again(c, path, page):
    after = re.search(r'name="after" value="(\d+)"', page)[1]
    return visit(c, path + "&after=" + after)


privacy = next(line[2:] for line in Path("docs/JAVA.md").read_text().splitlines()
               if line.startswith("> For a missing class"))
for notice in ("README.md", "docs/ANDROID.md", "docs/DESIGN.md"):
    assert privacy in Path(notice).read_text(), notice
assert OUTPUT.read_text() == generated(), "Refresh the guide with python3 tools/guide.py"
with server(Namespace(target="command", command=["./icebase"]), credentials(), "guide") as c:
    visit(c, "/setup?app=app", 303)
    c.login()
    assert 'name="name"' in visit(c, "/settings?view=add")
    assert "Recent changes" not in visit(c)
    form = visit(c, "/settings?view=add&name=Paper+Kite")
    assert 'name="id" value="paper-kite"' in form
    assert form.index('name="name"') < form.index('name="id"')
    visit(c, "/setup?app=missing", 404)
    assert len(APPS) == 6
    for app, kind, title, note in APPS:
        assert title in form and note in form and f'value="{app}"' in form
        name = 'Paper <script>"&'
        change(c, "add", name=name, id=app, kind=app)
        path = "/setup?app=" + app
        assert c.headers["Location"] == path
        section, = c.sql("SELECT section FROM dashboard_apps WHERE id=?", (app,))
        assert f'kind="{kind}"' in section[0]
        assert f'value="{app}" checked' in visit(c, "/settings?view=edit&app="+app)
        url = f"http://127.0.0.1:{c.port}"
        for tool in BUILDS:
            page = visit(c, path + "&tool=" + tool)
            assert "default-src 'none'" in c.headers["Content-Security-Policy"]
            assert "Paper &lt;script&gt;&quot;&amp;" in page and "<script" not in page
            assert "Waiting for the first report" in page and "Check again" in page
            assert "only on this computer" in page and "HTTPS" in page
            blocks = list(map(unescape, re.findall("<pre><code>(.*?)</code></pre>", page, re.S)))
            expected = [b.replace("@APP@", app).replace("@URL@", url) for b in snippets(app, kind, tool)]
            assert blocks == expected, (app, tool, blocks, expected)
            if kind == "native":
                assert ".rs" in page.split("<pre>")[0] and "13" in page
            else:
                assert privacy in page
                if kind != "android":
                    assert page.index("make client") < page.index("<pre>")
                    assert "client/build/repo" in page
                if kind == "server":
                    assert "initializer scanning" in page and "Plain servlets" in page
                    assert "listener and filter" in page and "web.xml" in page
                for option in BUILDS:
                    assert f'href="{path}&amp;tool={option}"' in page
        if app == "javafx":
            display(c, page)
            headers = {"Cookie": "; ".join(f"{k}={v}" for k, v in c.cookies.items()),
                       "Host": "reports.example:8443", "X-Forwarded-Proto": "https"}
            public = c.request(path, method="GET", headers=headers).decode()
            assert "https://reports.example:8443" in public and "only on this computer" not in public
            for host in ("bad..host", "-host.example", "bad_name", "999.1.2.3", "a"*64+".example"):
                invalid = c.request(path, method="GET", headers=headers | {"Host": host}).decode()
                assert "Enter the server address" in invalid and host not in invalid
            for host in ("bad<host>", "host:65536", "host:0", "[:::]"):
                c.request(path, status=400, method="GET", headers=headers | {"Host": host})
            for host in ("[::1]:8080", "EXAMPLE.org:65535", "localhost"):
                assert "https://" + host in c.request(path, method="GET", headers=headers | {"Host": host}).decode()
        change(c, "pause", id=app)
        paused = visit(c, path)
        assert "paused" in paused and "Waiting" not in paused
        change(c, "resume", id=app)
        if kind in ("native", "android"):
            report = json.loads(blocks[-1].split("-d '")[1][:-1])
        else:
            report = dict(CRASH, platform=app, exception_class="IcebaseTestCrash")
        fp = c.report(report)
        done = check_again(c, path, page)
        assert "It works" in done and "Waiting" not in done
        link = unescape(re.search(r'href="([^"]+)">Open the issue', done)[1])
        assert fp in link and "Test report" in visit(c, link)
        assert not c.metrics.exists() or not c.sql("SELECT * FROM session_hours", metrics=True)
        if app in ("native", "cli"):
            ordinary = dict(report, panic_line=42) if app == "native" else dict(report, stack_frames=[FRAME])
            real = c.report(ordinary)
            assert real != fp and c.report(ordinary) == real
            issues = c.tool("list_issues", product=app)["issues"]
            item, = [i for i in issues if real.startswith(i["id"])]
            assert item["occurrences"] == 2 and "Test report" not in item["title"]
            assert "IcebaseTestCrash" in item["title"]
    metrics = c.tool("release_metrics", product="cli")
    assert metrics["crash_free_percent"] is None and metrics["edt_stall_free_percent"] is None
    assert all(row["sessions"] == 0 for row in metrics["releases"])
    c.report(dict(CRASH, platform="cli"))
    change(c, "add", id="real", kind="server")
    fp = c.report(dict(CRASH, platform="real"))
    path = "/setup?app=real"
    assert fp in visit(c, path)
    change(c, "remove", id="real", confirm="real")
    change(c, "add", id="real", kind="server")
    old = visit(c, path)
    assert "already received reports" in old and "It works" not in old
    assert "It works" not in check_again(c, path, old)
    fresh = c.report(dict(CRASH, platform="real", exception_class="demo.New"))
    c.report(dict(CRASH, platform="real"))
    done = check_again(c, path, old)
    assert "It works" in done and fresh in done and fp not in done
print("PASS setup guide")
