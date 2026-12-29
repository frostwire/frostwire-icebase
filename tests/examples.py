"""Build the guide projects with each build tool and verify delivery to real Icebase."""
import base64
import json
import os
from pathlib import Path
import shutil
import socket
import sqlite3
import subprocess
import tempfile
import textwrap
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "client/build"
CACHE = BUILD / "setup"
TOOLS = CACHE / "tools/build"
REPO = BUILD / "repo"
M2 = CACHE / "m2"
OFFLINE = os.getenv("OFFLINE") == "1"
GRADLE = [str(ROOT / "client/gradlew"), "-q", "--no-watch-fs"] + (["--offline"] if OFFLINE else [])
ENV = {k: v for k, v in os.environ.items() if not k.startswith("ICEBASE_")}
JAVA = ROOT / "tests/java"
PROJECTS = ROOT / "examples/setup"
GUIDE = (ROOT / "docs/JAVA.md").read_text()


def snippet(text, region):
    start, end = "BEGIN " + region, "END " + region
    assert text.count(start) == text.count(end) == 1
    lines = text.split(start)[1].split(end)[0].splitlines()[1:-1]
    block = textwrap.dedent("\n".join(lines))
    assert block and block in GUIDE, f"Update docs/JAVA.md to match {region}: {block}"
    return block


def prepare():
    shutil.copytree(JAVA / "tools", CACHE / "tools", dirs_exist_ok=True)
    subprocess.run(GRADLE + ["tools"], cwd=CACHE / "tools", check=True, env=ENV)
    # Stage the exact jar from this checkout even when Maven is offline.
    group = "com/frostwire/icebase-client"
    shutil.copytree(REPO / group, M2 / group, dirs_exist_ok=True)


def build(folder, kind, buildfile, boot):
    source = PROJECTS / kind
    shutil.copytree(source / "src", folder / "src")
    text = (source / buildfile).read_text()
    for region in ("repository", "dependency"):
        snippet(text, region)
    main = (source / "src/main/java/demo/Main.java").read_text()
    if kind in ("cli", "javafx", "swing"):
        snippet(main, "start")
    else:
        assert "icebase" not in main.lower()
    # Only the repository and Boot generation change for the test.
    text = text.replace("https://dl.frostwire.com/maven", REPO.as_uri())
    if boot:
        assert "3.5.6" in text
        text = text.replace("3.5.6", boot)
    (folder / buildfile).write_text(text)
    war = kind.startswith("servlet/")
    if buildfile == "pom.xml":
        command = [str(TOOLS / "apache-maven-3.9.9/bin/mvn"), "-q", "-B",
                   "-Dmaven.repo.local=" + str(M2)]
        if OFFLINE:
            command.append("-o")
        command.append("package")
        if not war:
            command += ["org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath",
                        "-Dmdep.outputFile=classpath"]
        subprocess.run(command, cwd=folder, check=True, env=ENV)
        if war:
            return folder / "target/demo-1.war"
        return "target/classes" + os.pathsep + (folder / "classpath").read_text().strip()
    shutil.copy(source / "settings.gradle", folder)
    subprocess.run(GRADLE + ["war" if war else "installDist"], cwd=folder, check=True, env=ENV)
    return folder / "build/libs/demo.war" if war else "build/install/demo/lib/*"


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def wait_for(process, condition):
    until = time.monotonic() + 30
    while process.poll() is None and time.monotonic() < until:
        try:
            if condition():
                return
        except OSError:
            pass
        time.sleep(.1)
    raise AssertionError(f"Startup failed: {process.args[0]} (exit {process.poll()})")


def stop(process):
    process.terminate()
    try:
        process.wait(timeout=5)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait()


def run(folder, kind, artifact, freeze=False):
    web = kind.startswith("servlet/") or kind == "spring-boot"
    data = folder / ("freeze" if freeze else "server")
    data.mkdir()
    config = ROOT / "examples/java.toml"
    sample = (PROJECTS / "settings.txt").read_text()
    lines = snippet(sample, "server" if web else "desktop") + "\n" + snippet(sample, "test")
    options = dict(line.removeprefix("export ").split("=", 1) for line in lines.splitlines())
    listen = port()
    settings = dict(ENV, ICEBASE_PORT=str(listen), ICEBASE_DATA_DIR=str(data),
                    ICEBASE_PRESENCE_HASH_KEY_B64=base64.b64encode(os.urandom(32)).decode())
    server = subprocess.Popen([ROOT / "icebase", "serve", "--config", config], env=settings,
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        def ready():
            with socket.create_connection(("127.0.0.1", listen), timeout=1):
                return True
        wait_for(server, ready)
        env = dict(ENV, **options)
        env["ICEBASE_URL"] = f"http://127.0.0.1:{listen}"
        env["ICEBASE_SPOOL"] = str(data / "spool")
        command = ["java", "-Djava.io.tmpdir=" + str(data)]
        if freeze:
            del env["ICEBASE_TEST"]
            env["ICEBASE_STUCK_SECONDS"] = "1"
            command += ["-cp", artifact, JAVA / "FxFreeze.java"]
        elif isinstance(artifact, Path):
            http = port()
            command += ["-cp", TOOLS / Path(kind).name / "*", JAVA / "Container.java",
                        str(http), artifact]
        else:
            command += ["-cp", artifact, "demo.Main"]
            if web:
                http = port()
                command += ["--server.address=127.0.0.1", f"--server.port={http}"]
        log = data / "output"
        with log.open("w") as output:
            child = subprocess.Popen(command, cwd=folder, env=env, stdout=output, stderr=output)
            try:
                if web:
                    def hello():
                        with urllib.request.urlopen(f"http://127.0.0.1:{http}/", timeout=2) as response:
                            return response.read() == b"Hello"
                    wait_for(child, hello)
                    wait_for(child, lambda: reports(data))
                else:
                    assert child.wait(timeout=25) == 0
                    if not freeze:
                        assert "Hello" in log.read_text().splitlines()
                rows = reports(data)
                assert len(rows) == 1, rows
                row, = rows
                assert row["platform"] == options["ICEBASE_APP"]
                if freeze:
                    assert row["report_type"] == "strictmode"
                    assert row["violation_class"] == "javafx.application.Platform.runLater"
                    assert any(frame["method"] == "freeze" for frame in row["stack_frames"])
                else:
                    assert row["exception_class"] == "IcebaseTestCrash" and row["stack_frames"] == []
            except Exception:
                print(log.read_text())
                raise
            finally:
                stop(child)
    finally:
        stop(server)


def desktop_checks(folder):
    lib = folder / "build/install/demo/lib"
    client, = lib.glob("icebase-client-*.jar")
    fx = [p for p in lib.glob("javafx-*.jar") if p.stat().st_size > 1024]
    classes = folder / "classes"
    child = folder / "child"
    subprocess.run(["javac", "-cp", lib / "*", "-d", classes, JAVA / "FxLauncher.java",
                    JAVA / "SwingFreeze.java", JAVA / "FxChild.java"], check=True)
    subprocess.run(["javac", "-cp", lib / "*", "-d", child, JAVA / "FxFreeze.java"], check=True)
    manifest = folder / "manifest"
    manifest.write_text("Implementation-Version: 3.7\n")
    app = folder / "launcher.jar"
    subprocess.run(["jar", "cfm", app, manifest, "-C", classes, "demo"], check=True)

    def preview(*args):
        env = dict(ENV, ICEBASE_PREVIEW="true", ICEBASE_APP="canvas", ICEBASE_STUCK_SECONDS="1",
                   ICEBASE_URL="http://127.0.0.1:8788", ICEBASE_SPOOL=str(folder / "spool"))
        log = subprocess.run(["java", *args], env=env, check=True, timeout=25,
                             stderr=subprocess.PIPE, text=True).stderr
        rows = [json.loads(line) for line in log.splitlines() if line.startswith('{"platform"')]
        reports = [row for row in rows if "report_type" in row]
        assert len(reports) == 1, log
        return reports[0]

    launch = preview("-Dicebase.test=true", "--module-path", os.pathsep.join(map(str, fx)),
                     "--add-modules", "javafx.graphics", "-cp", f"{client}{os.pathsep}{app}", "demo.FxLauncher")
    assert launch["app_version"] == "3.7", launch
    for event, args in [("javafx.application.Platform.runLater", ["FxChild", child, *fx]),
                        ("java.awt.event.InvocationEvent", ["SwingFreeze"])]:
        row = preview("--limit-modules", "java.desktop,jdk.unsupported", "-cp",
                      f"{client}{os.pathsep}{classes}", *args)
        assert row["violation_class"] == event and "gc_count" not in row, row


def reports(data):
    db = data / "icebase.sqlite3"
    if not db.exists():
        return []
    with sqlite3.connect(db) as connection:
        return [json.loads(row[0]) for row in connection.execute("SELECT payload_json FROM reports ORDER BY id")]


if __name__ == "__main__":
    prepare()
    for kind in ("cli", "swing", "servlet/javax", "servlet/jakarta", "spring-boot", "javafx"):
        for boot in (["3.5.6", "4.0.0"] if kind == "spring-boot" else [None]):
            for buildfile in ("pom.xml", "build.gradle", "build.gradle.kts"):
                print(kind, boot or "", buildfile, flush=True)
                with tempfile.TemporaryDirectory(dir=CACHE) as work:
                    folder = Path(work)
                    artifact = build(folder, kind, buildfile, boot)
                    run(folder, kind, artifact)
                    if kind == "javafx" and buildfile == "build.gradle.kts":
                        run(folder, kind, artifact, freeze=True)
                        desktop_checks(folder)
    print("PASS all Java examples and JavaFX freeze")
