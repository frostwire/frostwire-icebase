"""The parts of tools/release.py that need no network."""
import sys
import tarfile
import tempfile
import zipfile
import xml.dom.minidom
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
sys.dont_write_bytecode = True
import release  # noqa: E402


def stops(call, *args):
    try:
        call(*args)
    except release.Stop:
        return True
    return False


body = "One word after another. " * 10
assert release.notes(f"# Icebase 1.2.0: Faster\n\n{body}", "1.2.0")[0] == "Icebase 1.2.0: Faster"
for bad in (f"# Icebase 1.1.0: Old\n{body}", f"Icebase 1.2.0: x\n{body}", "# Icebase 1.2.0: Short\nx", f"# Icebase 1.2.0: A\nTODO {body}"):
    assert stops(release.notes, bad, "1.2.0"), bad

release.dated("1.2.0 2027-01-07\n\n  - New\n\n1.1.0 2026-12-28\n", "1.2.0")
for bad in ("1.2.0 UNRELEASED\n\n  - New\n", "1.1.0 2026-12-28\n\n  - Old\n", "1.2.0 2027-01-07\n\n1.1.0 2026-12-28\n\n  - Old\n", ""):
    assert stops(release.dated, bad, "1.2.0"), bad

version = release.package_version((ROOT / "package.blood").read_text())
guides = {name: (ROOT / name).read_text() for name in ("docs/JAVA.md", "docs/ANDROID.md", "docs/DESIGN.md")}
assert release.stale(guides, version) == [], "the guides name another version than package.blood"
assert release.stale({"a": "com.frostwire:icebase-client:1.0.0", "b": ""}, "1.1.0") == ["a", "b"]

assert release.newest(b"<latest>1.3.0</latest><release>1.2.0</release>") == "1.2.0"
assert release.newest(None) is None
page = "'com.frostwire:icebase-client:1.2.0' 'com.frostwire:icebase-android:1.2.0'" + " ".join(map(release.archive_name, release.PROGRAMS))
assert release.offered(page, "1.2.0") and not release.offered(page, "1.2") and not release.offered(page[:40], "1.2.0")
assert not release.offered(page.replace("icebase-macos-arm64.tar.gz", ""), "1.2.0")
assert release.with_link("Text", "T", "https://x/").startswith("**Blog post:** [T](https://x/)\n\nText")
xml.dom.minidom.parseString(release.card("Icebase 1.2.0: Faster & <smaller> " + "word " * 40, "1.2.0"))

# A jar that doesn't match its checksum, or isn't the newest version, is not published.
good = {".jar": b"jar", ".jar.sha1": b"9b2f3b5d", ".xml": b"<release>1.2.0</release>"}
good[".jar.sha1"] = release.hashlib.sha1(b"jar").hexdigest().encode()
def serve(files):
    return mock.patch.object(release, "get", lambda url: next((files[e] for e in (".jar.sha1", ".jar", ".xml") if url.endswith(e)), None))
one = release.Release("1.2.0", False)
with serve(good):
    assert one.in_maven()
for change in ({".jar": b"other"}, {".jar": None}, {".jar.sha1": None}, {".xml": b"<release>1.1.0</release>"}):
    with serve({**good, **change}):
        assert not one.in_maven(), change

# The names in install.sh and CI are the ones that are published, and an archive holds one program.
workflow = (ROOT / ".github/workflows/ci.yml").read_text().replace("${{ matrix.arch }}", "x86_64") + "name: icebase-linux-aarch64\n"
assert all(f"name: {p}\n" in workflow for p in release.PROGRAMS), "CI doesn't keep every program"
with tempfile.TemporaryDirectory() as folder:
    for name in release.PROGRAMS:
        program, archive = Path(folder, name), Path(folder, release.archive_name(name))
        program.write_bytes(b"program")
        release.pack(program, archive)
        if archive.suffix == ".zip":
            with zipfile.ZipFile(archive) as z:
                assert z.namelist() == ["icebase.exe"] and z.read("icebase.exe") == b"program"
        else:
            with tarfile.open(archive) as tar:
                entry, = tar.getmembers()
                assert (entry.name, entry.mode, entry.uid, entry.uname) == ("icebase", 0o755, 0, ""), entry
    assert release.sums([archive]) == f"{release.hashlib.sha256(archive.read_bytes()).hexdigest()}  {archive.name}\n"

# Nothing public happens without the tag typed.
with mock.patch("builtins.input", lambda _: "yes"):
    assert stops(one.confirm, "Publish")
print("PASS release script")
