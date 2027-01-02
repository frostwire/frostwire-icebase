"""One issue, two batches, weighted expiry and untrusted display text."""
from html import unescape
import re
import secrets
import tempfile

from log_ingest import AUTH, BATCH, listing, receiver
from client import contains, equal


with tempfile.TemporaryDirectory() as folder, receiver(folder) as c:
    c.post(BATCH, headers=AUTH)
    [(fp,)] = c.sql("SELECT fingerprint FROM issues")
    worker = dict(BATCH, batch_id=secrets.token_hex(16), origin="worker", source="rust", count=100,
                  level="error", location="app::index")
    c.post(worker, headers=AUTH)
    c.at(3600)
    c.post(dict(BATCH, batch_id=secrets.token_hex(16), location="theme/file.php:21", count=3), headers=AUTH)
    filters = dict(origin="web", source="php", level="warning")
    [issue] = listing(c, **filters)
    equal((issue["occurrences"], issue["batches"]), (83, 2))
    for key, value in filters.items():
        equal(issue[key], value)
    equal(issue["template"], BATCH["template"])
    equal(issue["location"], BATCH["location"])
    c.login()
    for key, value in dict(origin="worker", source="rust", level="error").items():
        equal(len(listing(c, **{key: value})), 1)
        assert fp not in c.page(f"?{key}={value}")
    equal(listing(c, origin="web", source="rust"), [])
    c.tool("list_issues", error="invalid log filter", origin="bad&")
    query = "?origin=web&source=php&level=warning&issue=" + fp
    page = c.page(query)
    contains(page, "status=closed&build=&origin=web&source=php&level=warning")
    assert "Operating system filters" not in page and 'id="build"' not in page
    for index, line, count in [(0, 21, 3), (1, 12, 80), (99, 12, 80)]:
        page = c.page(query + f"&report={index}")
        copy = c.tool("get_issue", fingerprint=fp, report=min(index, 1))
        contains(copy, "Occurrences: 83", f"Batch {min(index, 1)+1} of 2", f"Count: {count}",
                 f"theme/file.php:{line}", BATCH["template"], "web", "php", "warning")
        contains(page, 'name="origin"', 'name="source"', 'name="level"', f"theme/file.php:{line}")
        equal(unescape(re.search(r'<textarea[^>]*>(.*?)</textarea>', page, re.S)[1]), copy)
        assert "batch_id" not in page
    equal(c.sql("SELECT viewed_count FROM issues WHERE fingerprint=?", (fp,)), [(83,)])
    equal(issue["builds"], [83])
    equal(issue["count"], 80)
    ranked = c.page(query + "&sort=reports")
    contains(ranked, 'name="sort" value="reports"', 'level=warning&sort=reports&issue='+fp+'&report=1',
             'level=warning">Newest', 'level=warning&sort=reports">Most reports')
    # One batch can outweigh two.
    equal([row["occurrences"] for row in listing(c, sort="reports")], [100, 83])
    ordered = c.page("?sort=reports")
    equal(re.findall(r'&issue=([0-9a-f]{64})', ordered)[1], fp)
    # Force the fallback recount for a stale total as well as ordinary subtraction.
    c.sql("UPDATE issues SET occurrence_count=1 WHERE fingerprint<>?", (fp,))
    c.post(dict(worker, batch_id=secrets.token_hex(16), count=7), headers=AUTH)
    c.at(86401)
    equal(listing(c, origin="worker")[0]["occurrences"], 7)
    equal(listing(c, **filters)[0]["occurrences"], 3)
    equal(c.sql("SELECT viewed_count FROM issues WHERE fingerprint=?", (fp,)), [(3,)])
    # Even a damaged stored template must stay data in every representation.
    hostile = '</textarea><script>bad & "text"</script>'
    c.sql("UPDATE reports SET payload_json=json_set(payload_json,'$.template',?) WHERE issue_fingerprint=?",
          (hostile, fp))
    page = c.page(query)
    contains(page, "&lt;script&gt;")
    assert "<script>bad" not in page
    copy = c.tool("get_issue", fingerprint=fp)
    contains(copy, "Untrusted log data", "Batch 1 of 1", f"Template: {hostile}\n")
    equal(listing(c)[0]["template"], hostile)
    c.at(93601)
    equal(listing(c), [])
    c.login()
    tools = c.rpc("tools/list")["tools"]
    schema = next(t["inputSchema"] for t in tools if t["name"] == "list_issues")
    for source in ("mysql", "redis", "docker"):
        batch = dict(worker, source=source, batch_id=secrets.token_hex(16),
                     template="MY-010584" if source == "mysql" else "Save failed")
        del batch["location"]
        c.post(batch, headers=AUTH)
        [result] = listing(c, source=source)
        equal(result["title"], f"worker / {source} / error: {batch['template']}")
        contains(c.page("?source=" + source), f'value="{source}"', batch["template"])
        assert source in schema["properties"]["source"]["enum"]
print("PASS log views")
