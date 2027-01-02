"""Exercise the server-only protocol independently of the legacy corpus."""
from argparse import Namespace
from pathlib import Path
import json
import sys

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from client import contains, equal
from presence import beat, PATH, RELEASE
from reports import JAVA, FRAME
from run import credentials, server

target = Namespace(target="command", command=["./icebase", "--config", "examples/java.toml"])
with server(target, credentials(), "adapter") as c:
    c.login()
    for kind, fields in [
        ("stuck_request", dict(stalled_ms=1234)),
        ("blocked_event_loop", dict(stalled_ms=900)),
        ("pool_exhausted", dict(stalled_ms=1000, pool_size=5, queued_tasks=3)),
        ("deadlock", dict(deadlocked_threads=2)),
        ("process_stall", dict(stalled_ms=5000, gc_count=1, gc_time_ms=500, gc_window_ms=5100))
    ]:
        body = dict(JAVA, report_type=kind, platform="ledger", stack_frames=[FRAME], **fields)
        fp = c.report(body)
        equal(c.report(dict(body, app_build="12")), fp)
        for change in [dict(platform="canvas"), dict(path="/"), dict(os_name="arbitrary"),
                       dict(stack_frames=[dict(FRAME, method="m"*161)]),
                       dict(stack_frames=[dict(FRAME, line=2147483648)]),
                       dict(exception_class="x"), dict(cpu_count="0")]:
            c.report(body | change, False)
        for key in fields:
            c.report({k:v for k,v in body.items() if k!=key}, False)
            for bad in [True, -1, "1", 2**63-1]:
                c.report(body | {key:bad}, False)
        item, = c.tool("list_issues", kind=kind)["issues"]
        title = kind.replace("_"," ").capitalize()
        contains(item["title"], title, "Box.run")
        contains(c.tool("get_issue", fingerprint=fp), title, "demo.Box.run")
        contains(c.page("?kind="+kind), title, "Box.run")
        page = c.page("?build=&kind="+kind+"&sort=reports")
        contains(page, "Most reports", 'name="sort" value="reports"', 'name="kind"',
                 f'?status=open&build=&kind={kind}">Newest', f'&kind={kind}&sort=reports&issue={fp}')
        c.page(form=dict(action="select_build", kind=kind, build="12", sort="reports", csrf_token=c.csrf),
               status=303, location=f"?status=open&build=12&kind={kind}&sort=reports")
    counts = dict(requests=20, failed_requests=2, stuck_requests=1)
    sid = beat(c, platform="ledger", **counts)
    beat(c, sid, platform="ledger", **counts)
    for key in counts:
        for platform, value in [("canvas",0), ("ledger",True), ("ledger",1000000001)]:
            c.post(dict(RELEASE, session_id=sid, platform=platform, **{key:value}),400,PATH)
    response = c.rpc("tools/call", dict(name="release_metrics", arguments=dict(product="ledger")))
    metrics, = json.loads(response["content"][0]["text"])["request_metrics"]
    for key, value in counts.items():
        equal(metrics[key], 2*value)
    contains(c.page(), "Requests 40", "Failed 4", "Stuck 2")
print("PASS server adapter")
