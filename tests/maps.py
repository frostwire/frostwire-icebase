"""R8 ingestion. Pass --sample after building the APK or --large to time 68 MiB."""
from argparse import Namespace
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
import struct
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).parent / "parity"))
from client import contains, equal
from reports import CRASH
from run import credentials, server


def sha(data):
    return hashlib.sha256(data).digest()


def frame(cls, method, line):
    return {"class": cls, "method": method, "line": line}


def pack(src, dest, ok=True, timed=False, build="42"):
    cmd = ["./icebase","map","pack","--app","android","--build",build,"--input",src,"--output",dest]
    if timed:
        cmd = ["/usr/bin/time", "-l" if sys.platform=="darwin" else "-v", *cmd]
    proc = subprocess.run(cmd, stderr=None if timed else subprocess.PIPE)
    equal(proc.returncode, int(not ok))
    return proc.stderr


def mapping(src, body):
    digest = sha(body).hex()
    header = ('# compiler: R8\n# compiler_version: 9.5.29\n'
              '# {"id":"com.android.tools.r8.mapping","version":"2.2"}\n'
              f'# pg_map_id: {digest}\n# pg_map_hash: SHA-256 {digest}\n')
    src.write_bytes(header.encode()+body)
    return "r8-map-id-"+digest


def post(c, ident, stack, cause=None, **changes):
    r = dict(CRASH, platform="android", app_build="42", r8_map_id=ident, stack_frames=stack)
    if cause is not None:
        r.update(cause_frames=cause, cause_class="demo.Root")
    r.update(changes)
    c.post(r,202)
    fp, payload = c.sql("SELECT issue_fingerprint,payload_json FROM reports ORDER BY id DESC LIMIT 1")[0]
    data = json.loads(payload)
    derived = data.pop("_r8")
    del r["report_nonce"]
    equal(data,r)
    return fp, derived


def live_uploads(target, key, src, dest):
    from live_settings import change, visit

    body = b"".join(f"demo.Other{i} -> a{i}:\n    void run() -> a\n".encode() for i in range(4500))
    ident = mapping(src, body)
    pack(src, dest, build="beta")
    raw = dest.read_bytes()
    size = 120 * 1024
    assert len(raw) > size
    headers = {"X-Map-App": "android", "Authorization": "Bearer " + key}
    with server(target, credentials(), "maps") as c:
        def chunk(status, offset=0, auth=None):
            c.request("/private/map", raw[offset:offset+size], status, media="application/octet-stream",
                      headers=headers | {"X-Map-Offset": str(offset)} | (auth or {}))

        c.page()
        for path, status in [("/settings", 405), ("/setup", 405), ("/private/map", 403)]:
            visit(c, path, status, action="login", username="admin", password=c.password, csrf_token=c.csrf)
        c.login()
        app = dict(id="android", kind="android", packages="demo.")
        change(c, "add", **app)
        chunk(403, auth=c.auth)
        chunk(202)
        change(c, "pause", id="android")
        chunk(400, size)
        chunk(400)
        change(c, "resume", id="android")
        chunk(409, size)
        chunk(202)
        change(c, "edit", **app, build="digits")
        chunk(409, size)
        chunk(400)
        change(c, "edit", **app)
        chunk(202)
        change(c, "edit", id="android", kind="server")
        chunk(400)
        change(c, "edit", **app)
        chunk(409, size)
        chunk(202)
        change(c, "remove", id="android", confirm="android")
        chunk(400, size)
        chunk(400)
        change(c, "add", **app)
        chunk(409, size)
        chunk(202)
        # An unrelated pause and a display name edit leave this upload alone.
        change(c, "add", id="otherapp", kind="android")
        change(c, "pause", id="otherapp")
        change(c, "edit", **app, name="New name")
        for off in range(size, len(raw), size):
            chunk(202 if off + size < len(raw) else 201, off)
        translated = post(c, ident, [frame("a4499", "a", 1)], app_build="beta")[1]
        equal(translated["stack_frames"], [frame("demo.Other4499", "run", 1)])
        c.forbidden.add(key)
        c.privacy()


def check(c, src, dest, env, target):
    body = b"""demo.Window -> a:
    int privateField -> p
    4:8:void demo.Paint.draw():20:24 -> b
    4:8:void refresh():50 -> b
    9:20:void run():77:77 -> b
    2:4:void left():30:30 -> c
    4:6:void right():40:40 -> c
    void first(int) -> d
    void second() -> d
    21:21:void helper():55:55 -> e
    # {"id":"com.android.tools.r8.synthesized"}
"""
    ident = mapping(src,body)
    pack(src,dest)
    raw = dest.read_bytes()
    assert b"privateField" not in raw
    src.write_bytes(src.read_bytes()+b"\n")
    pack(src,dest,False)
    for line in [b"# "+b"x"*65536,b'    5:3:void bad():2 -> x']:
        mapping(src, body+line+b"\n")
        pack(src,dest,False)
    outlines = body+b'''    22:22:void outline():1:1 -> f
    # {"id":"com.android.tools.r8.outline"}
    # {"id":"com.android.tools.r8.synthesized"}
    23:23:void caller():2:2 -> g
    # {"id":"com.android.tools.r8.outlineCallsite","positions":{"1":25}}
    # {"id":"unknown"}
    # {"id":"another"}
'''
    future = mapping(src,outlines)
    contains(pack(src,dest),b"skipped 2")
    subprocess.run(["./icebase","map","upload",dest],env=env,check=True)
    trace = [frame("a","f",22),frame("a","g",23)]
    issue, outlined = post(c,future,trace)
    equal(issue,sha(b"crash|android|demo.Failure|demo.Window::caller").hex())
    contains(c.tool("get_issue",fingerprint=issue),"Failure in Window.caller","Window.outline(")
    moved = mapping(src,outlines.replace(b"void outline()",b"void demo.Other.outline()"))
    pack(src,dest,build="43")
    subprocess.run(["./icebase","map","upload",dest],env=env,check=True)
    equal(post(c,moved,trace,app_build="43")[0],issue)
    equal(outlined["stack_frames"],[frame("demo.Window","outline",1)|{"synthesized":True,"outline":True},
                                    frame("demo.Window","caller",2)|{"synthesized":True}])
    mapping(src,body)
    pack(src,dest)
    headers = {"X-Map-App":"android","X-Map-Offset":"0","Authorization":"Bearer "+env["ICEBASE_MAP_TOKEN"]}

    def send(data, status=400, **extra):
        c.request("/private/map",data,status,media="application/octet-stream",headers=headers | extra)

    # Make creation of the staging file fail without filling the disk.
    moved = c.data.with_name("away")
    c.data.rename(moved)
    try:
        send(raw,503)
        failed = subprocess.run(["./icebase","map","upload",dest],env=env,capture_output=True)
        assert failed.returncode
        contains(failed.stderr,b"503")
    finally:
        moved.rename(c.data)
    send(raw,403,**c.auth)
    send(raw,403,Origin="null")
    send(raw,400,**{"X-Map-App":"second"})
    send(raw,409,**{"X-Map-Offset":"128"})
    for bad in [raw[:-1], raw[:8], raw+b"x", bytes(32)+raw[32:]]:
        send(bad)

    def changed(start, value):
        bad = bytearray(raw)
        bad[start:start+len(value)] = value
        bad[:32] = sha(bad[32:])
        return bytes(bad)

    for offset, value in [(40,2**32-1),(44,255),(48,56),(48,2**32-1),(52,2**32-1)]:
        send(changed(offset,struct.pack("<I",value)))
    send(changed(32,b"IBMAP9"))
    send(changed(220,b"x"))
    send(changed(40,struct.pack("<I",2)))
    send(changed(raw.index(b"draw"),b"/bad"))
    send(changed(raw.index(b" R ")+1,b"I"))
    stack = [frame("a","b",6)]
    before, missing = post(c,ident,stack)
    equal(missing["stack_frames"],[stack[0] | {"unresolved":True}])
    assert post(c,"r8-map-id-"+"0"*64,stack)[0]!=before
    subprocess.run(["./icebase","map","upload",dest],env=env,check=True)
    send(raw,201)
    send(changed(raw.index(b"draw"),b"edit"),409)
    key = sha(("android|42|"+ident.removeprefix("r8-map-id-")).encode()).hex()
    installed = c.data / f"map-{key}.sqlite3"
    assert installed.is_file()
    # An old index can still carry the right digest but lack the class table.
    db = sqlite3.connect(installed)
    try:
        db.execute("DROP TABLE classes")
        db.commit()
    finally:
        db.close()
    for damage in [False, True]:
        if damage:
            installed.write_bytes(b"broken")
        assert post(c,ident,stack)[1]["unresolved"]
        send(raw,201)
        equal(post(c,ident,stack)[1]["stack_frames"][0],frame("demo.Paint","draw",22))
    contains(c.tool("get_issue", fingerprint=before),"a.b","[unresolved]")
    fp, result = post(c,ident,stack,[frame("a","b",10)])
    expected = [frame("demo.Paint","draw",22),frame("demo.Window","refresh",50)]
    equal(result,dict(stack_frames=expected,cause_frames=[frame("demo.Window","run",77)]))
    equal(fp,sha(b"crash|android|demo.Failure|demo.Paint::draw|demo.Window::refresh").hex())
    contains(c.tool("get_issue",fingerprint=fp),"Failure in Paint.draw","Window.run(Window.java:77)")
    c.login()
    contains(c.page("?product=android&issue="+fp),"Paint.java:22","Window.java:77")
    for changes in [dict(platform="second"),dict(app_build="43")]:
        assert post(c,ident,stack,**changes)[1]["unresolved"]
    for f in [frame("a","c",4),frame("a","d",-1),frame("a","b",21)]:
        equal(post(c,ident,[f])[1]["stack_frames"],[f | {"unresolved":True}])
    helper, mapped = post(c,ident,[frame("a","e",21)])
    assert mapped["stack_frames"][0]["synthesized"]
    contains(c.tool("get_issue",fingerprint=helper),"[synthesized]")
    equal(len(post(c,ident,stack*64)[1]["stack_frames"]),64)
    system = frame("android.os.Handler","dispatchMessage",32)
    mixed = stack+[system]
    other = mapping(src,body+b"demo.Other -> x:\n")
    pack(src,dest,build="43")
    subprocess.run(["./icebase","map","upload",dest],env=env,check=True)
    first, resolved = post(c,ident,mixed)
    second, _ = post(c,other,mixed,app_build="43")
    equal(first,second)
    equal(resolved,dict(stack_frames=expected+[system]))
    equal(post(c,ident,[frame("a","unknown",1)])[1],
          dict(stack_frames=[frame("demo.Window","unknown",1)]))
    native = [frame("a","is_valid",-2)]
    one, translated = post(c,ident,native)
    equal(translated,dict(stack_frames=[frame("demo.Window","is_valid",-2)]))
    equal(post(c,other,native,app_build="43")[0],one)

    # Class-only entries have no methods to recover the name from.
    named = mapping(src,body+b"demo.Broken -> b:\ndemo.Cause -> c:\ndemo.Absent -> x.y:\n")
    pack(src,dest)
    subprocess.run(["./icebase","map","upload",dest],env=env,check=True)
    equal(post(c,named,[frame("b","nativeCall",-2)])[1],
          dict(stack_frames=[frame("demo.Broken","nativeCall",-2)]))
    issue, names = post(c,named,stack,[system],exception_class="dev:b",cause_class="c")
    assert post(c,named,stack,[system],exception_class="dev:c",cause_class="c")[0]!=issue
    equal(issue,sha(b"crash|android|dev:demo.Broken|demo.Paint::draw|demo.Window::refresh|cause_class=demo.Cause").hex())
    equal(names["exception_class"],"dev:demo.Broken")
    equal(names["cause_class"],"demo.Cause")
    for view in [c.tool("get_issue",fingerprint=issue),c.page("?product=android&issue="+issue)]:
        contains(view,"Broken in Paint.draw","dev:demo.Broken","Caused by: demo.Cause")
    missing_id, names = post(c,named,stack,exception_class="java.lang.ClassNotFoundException",missing_class="x/y")
    equal(names["missing_class"],"demo.Absent")
    assert post(c,named,stack,exception_class="java.lang.ClassNotFoundException",missing_class="b")[0]!=missing_id
    contains(c.tool("get_issue",fingerprint=missing_id),"Missing class: demo.Absent")
    contains(c.page("?product=android&issue="+missing_id),"<dd>demo.Absent</dd>")

    # Several chunks, including a split record.
    ident=mapping(src,body+b"".join(f"demo.Other{i} -> a{i}:\n    void run() -> a\n".encode() for i in range(4500)))
    pack(src,dest)
    assert dest.stat().st_size>120*1024
    subprocess.run(["./icebase","map","upload",dest],env=env,check=True)
    equal(post(c,ident,[frame("a4499","a",1)])[1]["stack_frames"],[frame("demo.Other4499","run",1)])

    # Force an actual write failure on the index without filling the host disk.
    limit = """import os, resource, signal, sys
signal.signal(signal.SIGXFSZ, signal.SIG_IGN)
resource.setrlimit(resource.RLIMIT_FSIZE, (262144,262144))
os.execvp(sys.argv[1],sys.argv[1:])
"""
    # Repeated long owners fill the SQLite page cache before the last chunk.
    mapping(src,b"".join((f"demo.{'X'*170}{i} -> c{i}:\n" +
                        "    void render() -> a\n"*100).encode() for i in range(300)))
    pack(src,dest)
    limited = Namespace(target="command",command=[sys.executable,"-c",limit,*target.command])
    with server(limited,credentials(),"maps") as small:
        data = dest.read_bytes()
        for off in range(0,len(data),120*1024):
            part = data[off:off+120*1024]
            small.connection.request("POST","/private/map",part,headers | {
                "Content-Type":"application/octet-stream","X-Map-Offset":str(off)})
            reply = small.connection.getresponse()
            reply.read()
            if reply.status==503:
                assert off+len(part)<len(data)
                break
            equal(reply.status,202)
        else:
            raise AssertionError("index exceeded the file limit")
        assert not list(small.data.glob("map-*.sqlite3"))


def sample(c, dest, env):
    outputs = Path("client/android/sample/build/outputs")
    src = outputs/"mapping/release/mapping.txt"
    pack(src,dest)
    subprocess.run(["./icebase","map","upload",dest],env=env,check=True)
    sdk = Path(os.getenv("ANDROID_HOME",Path.home()/"Library/Android/sdk"))
    apk, = (outputs/"apk/release").glob("*.apk")
    dex = subprocess.check_output([sdk/"build-tools/36.0.0/dexdump","-d",apk],text=True)
    ident = re.search(r"r8-map-id-[0-9a-f]{64}",dex)[0]
    # Take an actual obfuscated method and DEX position from the APK.
    text = src.read_text()
    cls, block = re.search(r"\.ActivityState -> (\w+):\n((?:[ #].*\n)+)",text).groups()
    lo, line, method = re.search(r"(\d+):\d+:boolean active\(\):(\d+):\d+ -> (\w+)",block).groups()
    instructions = dex.split("] "+cls+"."+method+":()Z")[1].split("locals")[0]
    assert re.search(r"line="+lo+r"\b",instructions)
    # Find the call instruction inside the optimized activity callback.
    # R8 inlined ActivityState.activity into AndroidRuntime.change.
    call = f"L{cls};.{method}:()Z"
    for code in dex.split("insns size"):
        if call not in code or ":(I)V" not in code.splitlines()[1]:
            continue
        caller, name = re.search(r"\] (\w+)\.(\w+):\(I\)V",code).groups()
        pc = re.search(r"\|([a-f0-9]+): invoke-virtual .*"+re.escape(call),code)[1]
        pos = re.search(r"0x"+pc+r" line=(\d+)",code)[1]
        stack = [frame(cls,method,int(lo)), frame(caller,name,int(pos))]
        fp, result = post(c,ident,stack)
        contains(c.tool("get_issue", fingerprint=fp),f"ActivityState.active(ActivityState.java:{line})",
                 "ActivityState.activity(","AndroidRuntime.change(")
        print("APK",stack,"=>",result)
        return
    raise AssertionError("missing call to ActivityState.active in minified APK")


def large(src,dest):
    body=bytearray()
    i=0
    while len(body)<68*1024**2:
        body.extend(f"demo.components.Widget{i} -> c{i}:\n".encode())
        for j in range(12):
            body.extend(f"    {j+1}:{j+1}:void renderPart{j}(java.lang.String):45:45 -> a\n".encode())
        i+=1
    mapping(src,body)
    pack(src,dest,timed=True)
    print("Input and output bytes",src.stat().st_size,dest.stat().st_size,flush=True)
    return "r8-map-id-"+sha(body).hex(),i-1


with tempfile.TemporaryDirectory() as folder:
    root=Path(folder)
    src,dest=root/"mapping.txt",root/"release.ibmap"
    key=secrets.token_hex(32)
    config=root/"apps.toml"
    config.write_text(''.join(f'[[app]]\nid = "{app}"\nkind = "android"\npackages = "demo."\n' for app in ["android","second"]))
    target=Namespace(target="command",command=["env","ICEBASE_MAP_TOKEN_SHA256="+sha(key.encode()).hex(),
                                               "./icebase","--config",config])
    with server(target,credentials(),"maps") as client:
        env=dict(os.environ,ICEBASE_MAP_TOKEN=key,ICEBASE_URL=f"http://127.0.0.1:{client.port}")
        if "--large" in sys.argv:
            ident,last=large(src,dest)
            subprocess.run(["/usr/bin/time","-l" if sys.platform=="darwin" else "-v",
                            "./icebase","map","upload",dest],env=env,check=True)
            result=post(client,ident,[frame(f"c{last}","a",12)])[1]
            equal(result["stack_frames"],[frame(f"demo.components.Widget{last}","renderPart11",45)])
            print("Index bytes",next(client.data.glob("map-*.sqlite3")).stat().st_size)
        else:
            check(client,src,dest,env,target)
        if "--sample" in sys.argv:
            sample(client,dest,env)
        client.forbidden.add(key)
        client.privacy()
    if "--large" not in sys.argv:
        config.write_text("")
        live_uploads(target, key, src, dest)
print("PASS R8 maps")
