"""Live dashboard changes against the same folder across restarts."""
import re
import secrets
from urllib.parse import urlencode

from client import Client, digest
from reports import CRASH, FRAME


def visit(c, path="/settings", status=200, **form):
    cookie = "; ".join(f"{k}={v}" for k, v in c.cookies.items())
    data = urlencode(form).encode() if form else None
    return c.request(path, data, status, "POST" if form else "GET",
                     "application/x-www-form-urlencoded", {"Cookie": cookie}).decode()


def change(c, action, status=303, **form):
    return visit(c, status=status, action=action, csrf_token=c.csrf, **form)


def exercise(folder, log, server, port, password, token, issues):
    def client():
        return Client(folder, port, password, None, token, None)

    app = dict(id="paper", kind="server", name="A <B>", packages="demo.", fields="ready bool Ready")
    report = dict(CRASH, platform="paper", stack_frames=[FRAME], ready=True)
    new = secrets.token_hex(15)
    keys = folder / "icebase.env"
    original = keys.read_bytes()
    map_token = secrets.token_hex(32)
    keys.write_bytes(original + f"ICEBASE_MAP_TOKEN_SHA256={digest(map_token)}\n".encode())
    with server(folder, log):
        c = client()
        visit(c, action="add", status=303, **app)
        assert c.headers["Location"] == "/admin"
        c.page()
        visit(c, status=405, action="login", username="admin", password=password, csrf_token=c.csrf)
        c.login()
        assert 'href="/settings"' in visit(c, "/admin")
        visit(c, action="add", status=403, **app)
        assert "Application" in visit(c)
        for bad in [dict(id="bad/id"), dict(name="n"*81), dict(packages="demo"),
                    dict(name="x\nbad"), dict(fields="bad int:-1 Invalid"), dict(unknown="x")]:
            change(c, "add", 400, **(app | bad))
        change(c, "add", 413, id="x", name="x"*65537)
        assert "Packages" in visit(c, "/settings?view=add")
        change(c, "add", **app)
        assert c.headers["Location"] == "/setup?app=paper"
        assert f":{port}" in visit(c, "/setup?app=paper")
        assert "A &lt;B&gt;" in visit(c, "/settings?view=edit&app=paper")
        c.post(report)
        assert c.tool("list_issues")["total"] == 1
        change(c, "edit", **app, build="digits", grouping="stack")
        c.request("/", dict(report, app_build="a"), 400)
        c.post(dict(report, stack_frames=[dict(FRAME, line=5)]))
        assert c.tool("list_issues")["total"] == 2
        change(c, "pause", id="paper")
        c.post(report)
        c.post(dict(session_id=secrets.token_hex(16)), 200, "/presence")
        assert c.sql("SELECT count(*) FROM reports WHERE platform='paper'") == [(2,)]
        assert not c.metrics.exists() or c.sql("SELECT count(*) FROM session_hours", metrics=True) == [(0,)]
        change(c, "resume", id="paper")
        c.post(report)
        change(c, "remove", 400, id="paper", confirm="other")
        change(c, "remove", id="paper", confirm="paper")
        c.request("/", report, 400)
        assert c.sql("SELECT count(*) FROM reports WHERE platform='paper'") == [(3,)]
        assert "paper" not in issues(token)[1]
        change(c, "add", **app)
        assert "paper" in issues(token)[1]
        change(c, "site", site="Kōri")
        assert "Kōri" in visit(c, "/admin")
        change(c, "password", 400, current_password="incorrect", new_password=new)
        other = client()
        other.login("1")
        anonymous = client()
        anonymous.page()
        for _ in range(5):
            anonymous.page(form=dict(action="login", username="invalid", csrf_token=anonymous.csrf), status=401)
        change(c, "password", current_password=password, new_password=new)
        visit(other, status=303)
        assert "Recent changes" in visit(c)
        fresh = re.search(r"<code>([0-9a-f]{64})</code>", change(c, "token", 200))[1]
        assert issues(token)[0] == 401 and issues(fresh)[0] == 200
        # Only the separate upload credential gets as far as the media check.
        for bearer, status in [(token, 403), (fresh, 403), (map_token, 415)]:
            c.request("/private/map", b"", status, headers={"Authorization": "Bearer " + bearer})
        assert issues(map_token)[0] == 401
        assert fresh not in visit(c, "/settings?view=server")
        for secret in (new, fresh, password, token, map_token):
            assert secret not in log.read_text() and secret.encode() not in c.reports.read_bytes()
    password, token = new, fresh
    # Reusing the current database-backed MCP token disables uploads.
    keys.write_bytes(original + f"ICEBASE_MAP_TOKEN_SHA256={digest(token)}\n".encode())
    with server(folder, log):
        c = client()
        c.request("/private/map", b"", 404, headers=c.auth)
        c.login()
        assert "Kōri" in visit(c) and "paper" in issues(token)[1]
        c.post(report)
        c.sql("UPDATE reports SET received_at='2000-01-01T00:00:00Z' WHERE platform='paper'")
        assert "4 reports" in change(c, "retention_days", 200, retention_days=1)
        assert c.sql("SELECT count(*) FROM reports WHERE platform='paper'") == [(4,)]
        change(c, "retention_days", retention_days=1, confirm=1)
        visit(c)
        assert c.sql("SELECT count(*) FROM reports WHERE platform='paper'") == [(0,)]
        change(c, "retention_days", retention_days=0)
        # Only the older occurrence expires. The issue and its unread report survive.
        c.post(report)
        c.sql("UPDATE reports SET received_at='2000-01-01T00:00:00Z' WHERE platform='paper'")
        c.sql("UPDATE issues SET viewed_count=1 WHERE fingerprint IN (SELECT issue_fingerprint FROM reports WHERE platform='paper')")
        c.post(report)
        assert c.sql("SELECT count(*) FROM reports WHERE platform='paper'") == [(2,)]
        change(c, "retention_days", retention_days=1, confirm=1)
        visit(c)
        assert c.sql("SELECT occurrence_count,viewed_count,first_seen_at=received_at "
                     "FROM issues JOIN reports ON fingerprint=issue_fingerprint WHERE platform='paper'") == [(1, 0, 1)]
        change(c, "retention_days", retention_days=0)
        # A clock correction makes the last insert older than the previous one.
        c.sql("UPDATE reports SET received_at='2099-01-01T00:00:00Z' WHERE platform='paper'")
        c.post(report)
        last = c.sql("SELECT received_at FROM reports WHERE platform='paper' ORDER BY id DESC LIMIT 1")[0][0]
        assert f"Last report · {last}" in visit(c)
        c.sql("UPDATE reports SET received_at='2000-01-01T00:00:00Z' WHERE platform='paper'")
        c.sql("""WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<1000)
                 INSERT INTO reports(issue_fingerprint,received_at,report_type,platform,app_version,app_build,payload_json)
                 SELECT issue_fingerprint,received_at,report_type,platform,app_version,app_build,payload_json
                 FROM (SELECT * FROM reports WHERE platform='paper' LIMIT 1), n""")
        c.sql("UPDATE issues SET occurrence_count=1002, viewed_count=900 WHERE fingerprint IN "
              "(SELECT issue_fingerprint FROM reports WHERE platform='paper')")
        change(c, "retention_days", retention_days=1, confirm=1)
        visit(c)
        remaining = c.sql("SELECT count(*) FROM reports WHERE platform='paper'")[0][0]
        assert remaining == 802, remaining
        assert c.sql("SELECT occurrence_count,viewed_count FROM issues WHERE fingerprint IN "
                     "(SELECT issue_fingerprint FROM reports WHERE platform='paper')") == [(remaining, remaining-102)]
        for _ in range(5):
            visit(c)
        assert c.sql("SELECT count(*) FROM reports WHERE platform='paper'") == [(0,)]
        # Finishing the backlog arms the hourly timer.
        c.post(report)
        c.sql("UPDATE reports SET received_at='2000-01-01T00:00:00Z' WHERE platform='paper'")
        visit(c)
        assert c.sql("SELECT count(*) FROM reports WHERE platform='paper'") == [(1,)]
        change(c, "retention_days", retention_days=0)
        # An undercount must neither delete a live issue nor stall expiration.
        c.post(report)
        fp = c.sql("SELECT issue_fingerprint FROM reports WHERE platform='paper'")[0][0]
        c.sql("UPDATE issues SET occurrence_count=1 WHERE fingerprint IN "
              "(SELECT issue_fingerprint FROM reports WHERE platform='paper')")
        change(c, "retention_days", retention_days=1, confirm=1)
        visit(c)
        assert c.sql("SELECT issue_fingerprint FROM reports WHERE platform='paper'") == [(fp,)]
        assert (fp,) in c.sql("SELECT fingerprint FROM issues")
        change(c, "retention_days", retention_days=0)
        c.sql("UPDATE reports SET received_at='2000-01-01T00:00:00Z' WHERE platform='paper'")
        change(c, "retention_days", retention_days=1, confirm=1)
        visit(c)
        assert (fp,) not in c.sql("SELECT fingerprint FROM issues")
        change(c, "retention_days", retention_days=0)
        change(c, "edit", **app, cookie="shared")
        for i in range(15):
            change(c, "add", id=f"a{i}")
        change(c, "add", 400, id="overflow")
    keys.write_bytes(original)
    (folder / "icebase.toml").write_text('site="File site"\n[[app]]\nid="paper"\nname="File app"\n')
    with server(folder, log):
        c = client()
        c.login()
        page = visit(c)
        assert "File site" in page and "File app" in page and "icebase.toml" in page
        change(c, "edit", 400, **app)
        change(c, "site", 403, site="Another")
        c.request("/", report, 400)
    file_app = '[[app]]\nid="file"\n'
    for source, omitted in [(file_app, "paper"), (file_app + '[[app]]\nid="second"\n', "a14"),
                            (file_app.ljust(65536), "a0")]:
        # As bytes: text would grow past the size limit on Windows, by a CR per line.
        (folder / "icebase.toml").write_bytes(source.encode())
        with server(folder, log):
            c = client()
            c.login()
            page = visit(c)
            assert "<code>file</code>" in page
            assert f"Skipped dashboard app {omitted}" in page and f"Skipped dashboard app {omitted}" in log.read_text()
            assert c.sql("SELECT count(*) FROM dashboard_apps") == [(16,)]
            change(c, "add", 400, id="overflow")
    (folder / "icebase.toml").write_text("")
    with server(folder, log):
        c = client()
        c.login()
        assert "Skipped dashboard app" not in visit(c)
        c.post(report)
    (folder / "icebase.toml").write_text(file_app)
    with server(folder, log):
        c = client()
        c.login()
        assert "Skipped dashboard app paper" in visit(c)
        change(c, "site", site="New site")
        assert "New site" in visit(c)
        assert "taken" in change(c, "add", 400, id="paper")
        change(c, "pause", id="a0")
        change(c, "resume", id="a0")
        change(c, "edit", id="a0", name="Edited")
        change(c, "edit", 400, id="a0", cookie="shared")
        assert "Edited" in visit(c)
        change(c, "remove", id="a14", confirm="a14")
        change(c, "add", id="extra")
        change(c, "retention_days", 200, retention_days=365)
        change(c, "retention_days", retention_days=365, confirm=365)
        change(c, "retention_days", retention_days=0)
        password = secrets.token_hex(15)
        change(c, "password", current_password=new, new_password=password)
        assert "New MCP token" in change(c, "token", 200)
        assert "view=edit&amp;app=paper" in visit(c)
        editor = visit(c, "/settings?view=edit&app=paper")
        assert "A &lt;B&gt;" in editor and "ready bool Ready" in editor
        change(c, "edit", 400, **app, cookie="shared")
        # Repair would displace another app until a slot is free.
        change(c, "edit", 400, **app)
        change(c, "remove", id="extra", confirm="extra")
        change(c, "edit", **app)
        assert "Skipped dashboard app" not in visit(c)
        c.post(report)
    (folder / "icebase.toml").write_text(file_app + '[[app]]\nid="second"\n')
    with server(folder, log):
        c = client()
        c.login()
        assert "Skipped dashboard app a13" in visit(c)
        change(c, "remove", id="a13", confirm="a13")
        assert "Skipped dashboard app" not in visit(c)
    print("PASS live dashboard settings")
