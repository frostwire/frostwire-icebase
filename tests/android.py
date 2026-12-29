"""Android exits through storage, issue copy and the dashboard."""
from argparse import Namespace
from pathlib import Path
import hashlib
import sys

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from client import contains, equal
from reports import JAVA, CRASH
from run import credentials, server

target = Namespace(target="command", command=["./icebase", "--config", "examples/frostwire.toml"])
with server(target, credentials(), "android") as c:
    c.login()
    c.request("/private/map",b"",404,media="application/octet-stream",headers=c.auth)
    body = dict(JAVA, platform="android", report_type="process_exit", reason="native", importance="foreground")
    frame = dict(library="libdemo.so", function="draw<T>&", build_id="abc", rel_pc="12c")
    report = dict(body, native_frames=[frame])
    fp = c.report(report)
    equal(fp, hashlib.sha256(b"process_exit|android|native|libdemo.so|abc|12c").hexdigest())
    equal(c.report(dict(report, importance="gone", app_build="12")), fp)
    contains(c.tool("get_issue", fingerprint=fp), "Native crash in libdemo.so at draw", "draw<T>&", "foreground 1", "gone 1")
    contains(c.page("?product=android&issue="+fp), "draw&lt;T&gt;&amp;", "gone 1")
    unknown = dict(frame,library="unknown",function="",build_id="",rel_pc="abc")
    equal(c.report(dict(body,native_frames=[unknown]*8+[frame])),fp)
    contains(c.tool("get_issue",fingerprint=fp),"unknown+0xabc")
    mixed = c.report(dict(body,native_frames=[unknown,dict(frame,function="",rel_pc="1a"),frame]))
    empty = c.report(dict(body,native_frames=[unknown]))
    titles = {i["id"]: i["title"] for i in c.tool("list_issues", product="android")["issues"]}
    equal((titles[mixed[:12]], titles[empty[:12]]), ("Native crash in libdemo.so at 0x1a", "Native crash"))
    equal(c.report(body),empty)
    equal(c.report(dict(body,app_build="12",native_frames=[dict(unknown,rel_pc="def")])),empty)
    for change in [dict(platform="desktop"), dict(reason="low_memory"), dict(importance="private"),
                   dict(exception_class="A"), dict(stack_frames=[]), dict(native_frames={}),
                   dict(native_frames={"0":frame}), dict(native_frames=[frame]*65)]:
        c.report(report | change, False)
    for bad in [dict(library="/private"), dict(build_id="FF"), dict(rel_pc="1"*17),
                dict(function=None), dict(function="a/b"), dict(pc=0)]:
        c.report(dict(body, native_frames=[frame | bad]), False)
    noid = dict(body, native_frames=[dict(frame, function="", build_id="")]*64)
    assert c.report(noid) != c.report(dict(noid, app_build="12"))
    for reason in ["native","low_memory","initialization","foreground_service","excessive_resource"]:
        c.report(dict(body, reason=reason))
    c.report(dict(CRASH,platform="android",r8_map_id="bad"),False)
print("PASS Android exits")
