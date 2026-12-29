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
from reports import CRASH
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
            if kind != "native":
                for option in BUILDS:
                    assert f'href="{path}&amp;tool={option}"' in page
        if app == "javafx":
            display(c, page)
            headers = {"Cookie": "; ".join(f"{k}={v}" for k, v in c.cookies.items()),
                       "Host": "reports.example:8443", "X-Forwarded-Proto": "https"}
            public = c.request(path, method="GET", headers=headers).decode()
            assert "https://reports.example:8443" in public and "only on this computer" not in public
            c.request(path, status=400, method="GET", headers=headers | {"Host": "bad<host>"})
        change(c, "pause", id=app)
        paused = visit(c, path)
        assert "paused" in paused and "Waiting" not in paused
        change(c, "resume", id=app)
        if kind in ("native", "android"):
            report = json.loads(blocks[-1].split("-d '")[1][:-1])
        else:
            report = dict(CRASH, platform=app, exception_class="IcebaseTestCrash")
        fp = c.report(report)
        done = visit(c, path)
        assert "It works" in done and "Waiting" not in done
        link = unescape(re.search(r'href="([^"]+)">Open the issue', done)[1])
        assert fp in link and "Test report" in visit(c, link)
        assert not c.metrics.exists() or not c.sql("SELECT * FROM session_hours", metrics=True)
    metrics = c.tool("release_metrics", product="cli")
    assert metrics["crash_free_percent"] is None
    assert all(row["sessions"] == 0 for row in metrics["releases"])
    c.report(dict(CRASH, platform="cli"))
    change(c, "add", id="real", kind="server")
    fp = c.report(dict(CRASH, platform="real"))
    assert fp in visit(c, "/setup?app=real")
print("PASS setup guide")
