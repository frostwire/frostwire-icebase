#!/usr/bin/env python3
"""Release Icebase on every channel and check each one: `make release VERSION=1.2.0 [GO=1]`.

Without GO=1 it only says what is done and what is left. Every step looks at the live channel first,
so a release that stopped half way is finished by running the same command again. The first step that
others can see asks to type the tag.

Before: date the first section of changelog.txt, set the version in package.blood and in the guides, write releases/VERSION.md (first line
`# Icebase VERSION: headline`; it becomes the GitHub release and the blog post), push, wait for CI.

The programs are the ones CI built and tested for this commit. Publishing the jars is what puts the
version on www.frostwire.com/downloads: the page reads the Maven repository.

Needs gh, a JDK, the Android SDK, pandoc and rsvg-convert, `git config icebase.mavenDest HOST:FOLDER`,
and frostwire-tools and frostwire-jlibtorrent next to this checkout, for the blog.
"""
import hashlib
import importlib.util
import json
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPO = "frostwire/frostwire-icebase"
MAVEN = "https://dl.frostwire.com/maven"
DOWNLOADS = "https://www.frostwire.com/downloads"
ARTIFACTS = ("icebase-client", "icebase-android")
PROGRAMS = ("icebase-linux-x86_64", "icebase-linux-aarch64")
STEPS = ("check", "ci", "tag", "github", "maven", "website", "blog")


class Stop(Exception):
    """A step can't go on. The message says what to do."""


def require(condition, message):
    if not condition:
        raise Stop(message)


def run(*args, check=True):
    result = subprocess.run(args, cwd=ROOT, text=True, capture_output=True)
    if check and result.returncode:
        raise Stop(f"{' '.join(args)} failed:\n{result.stdout[-3000:]}{result.stderr[-3000:]}")
    return result.stdout.strip()


def get(url):
    """The body of url, or None if it isn't there. A missing jar redirects to a page, so no redirects."""
    done = subprocess.run(["curl", "-sS", "--fail", "--max-time", "60", "-w", "%{http_code}", url], capture_output=True)
    return done.stdout[:-3] if done.returncode == 0 and done.stdout[-3:] == b"200" else None


def wait_for(ready, message, seconds=120):
    """The web server remembers for 30 seconds that a file was missing."""
    end = time.monotonic() + seconds
    while not ready():
        require(time.monotonic() < end, message)
        time.sleep(5)


# What can be tested without a network: tests/release.py

def notes(text, version):
    """(title, body) of releases/VERSION.md."""
    title, _, body = text.partition("\n")
    require(re.fullmatch(rf"# Icebase {re.escape(version)}: \S.*", title), f"Start with `# Icebase {version}: headline`")
    require(len(body.split()) > 30 and "TODO" not in body, "The release notes aren't finished")
    return title[2:], body.strip() + "\n"


def dated(changelog, version):
    """Stops unless the changelog begins with `VERSION YYYY-MM-DD` and says something about it."""
    first, _, rest = changelog.partition("\n")
    require(re.fullmatch(re.escape(version) + r" \d{4}-\d{2}-\d{2}", first), f"changelog.txt must begin with `{version} YYYY-MM-DD`, not {first!r}")
    require(re.match(r"\s*- \S", rest), f"changelog.txt says nothing about {version}")


def package_version(text):
    return re.search(r'^    version: "([^"]+)"', text, re.M).group(1)


def stale(files, version):
    """The files whose Gradle lines name another version."""
    found = {name: set(re.findall(r"com\.frostwire:icebase-(?:client|android):([\w.]+)", text)) for name, text in files.items()}
    return [name for name, versions in found.items() if versions != {version}]


def newest(metadata):
    found = re.search(rb"<release>([^<]+)</release>", metadata or b"")
    return found.group(1).decode() if found else None


def offered(page, version):
    """Whether the downloads page has the Gradle line of every jar."""
    return all(f"com.frostwire:{a}:{version}'" in page for a in ARTIFACTS)


def with_link(body, title, url):
    return f"**Blog post:** [{title}]({url})\n\n{body}"


def card(title, version):
    """The featured image of the blog post."""
    logo = (ROOT / "logo/icebase.svg").read_text().replace("<svg ", '<svg x="820" y="110" width="300" height="410" ', 1)
    words, lines = title.split(": ", 1)[1].split(), [""]
    for word in words:
        if len(lines[-1]) + len(word) > 34:
            lines.append("")
        lines[-1] = f"{lines[-1]} {word}".strip()
    escape = lambda s: s.replace("&", "&amp;").replace("<", "&lt;")
    text = "".join(f'<text x="90" y="{400 + 50 * i}" font-size="38" fill="#e8f1fb">{escape(s)}</text>' for i, s in enumerate(lines[:4]))
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="630" font-family="Helvetica Neue, Arial, sans-serif">'
            '<rect width="1200" height="630" fill="#0c2340"/>' + logo +
            '<text x="90" y="215" font-size="110" font-weight="700" fill="#ffffff">Icebase</text>'
            f'<text x="90" y="315" font-size="72" font-weight="700" fill="#7fd4f7">{version}</text>{text}</svg>')


class Release:
    def __init__(self, version, go):
        self.version, self.go, self.tag = version, go, "v" + version
        self.confirmed = False
        self.work = ROOT / ".run" / "release" / version

    def confirm(self, action):
        if not self.confirmed:
            require(input(f"{action}, then the steps after it. Type {self.tag} to go on: ").strip() == self.tag, "Stopped")
            self.confirmed = True

    # A step returns None when it is done, or what it would do.

    def check(self):
        read = lambda name: (ROOT / name).read_text()
        found = package_version(read("package.blood"))
        require(found == self.version, f"package.blood says {found}")
        dated(read("changelog.txt"), self.version)
        old = stale({name: read(name) for name in ("docs/JAVA.md", "docs/ANDROID.md", "docs/DESIGN.md")}, self.version)
        require(not old, f"Another version in {', '.join(old)}")
        require("https://example.com" not in read("install.sh"), "install.sh still has the placeholder address")
        path = ROOT / "releases" / f"{self.version}.md"
        require(path.exists(), f"Write {path.relative_to(ROOT)}")
        self.title, self.body = notes(path.read_text(), self.version)
        require(not run("git", "status", "--porcelain"), "Commit first")
        run("git", "fetch", "-q", "--tags", "origin")
        head = run("git", "rev-parse", "HEAD")
        tagged = run("git", "rev-parse", "-q", "--verify", self.tag + "^{commit}", check=False)
        self.sha = tagged or head
        require(head == self.sha, f"Check out {self.tag} to finish its release: git checkout {self.tag}")
        require(run("git", "merge-base", "origin/master", self.sha) == self.sha, "Push master first")
        self.dest = run("git", "config", "icebase.mavenDest", check=False)
        require(self.dest, "Set `git config icebase.mavenDest HOST:FOLDER`")

    def ci(self):
        runs = json.loads(run("gh", "run", "list", "-R", REPO, "--workflow", "ci.yml", "--commit", self.sha, "--event", "push",
                              "--json", "databaseId,status,conclusion", "-L", "1"))
        require(runs, "No CI run for this commit")
        self.run_id = str(runs[0]["databaseId"])
        if runs[0]["status"] != "completed":
            if not self.go:
                return f"wait for CI run {self.run_id}"
            run("gh", "run", "watch", self.run_id, "-R", REPO, "--interval", "30", check=False)
            return self.ci()
        require(runs[0]["conclusion"] == "success", f"CI run {self.run_id} is red")

    def tag_step(self):
        if run("git", "ls-remote", "origin", f"refs/tags/{self.tag}"):
            return None
        if not self.go:
            return f"tag {self.sha[:9]} as {self.tag}"
        self.confirm(f"Tag {self.sha[:9]} as {self.tag}")
        run("git", "tag", "-a", self.tag, "-m", f"Icebase {self.version}", self.sha)
        run("git", "push", "-q", "origin", f"refs/tags/{self.tag}")

    def github(self):
        found = run("gh", "release", "view", self.tag, "-R", REPO, "--json", "isDraft", check=False)
        if found and not json.loads(found)["isDraft"]:
            return None
        if not self.go:
            return "publish the GitHub release with the programs and the installer"
        self.confirm("Publish the GitHub release")
        folder = self.work / "assets"
        folder.mkdir(parents=True, exist_ok=True)
        files = []
        for name in PROGRAMS:
            if not (folder / name).exists():
                run("gh", "run", "download", self.run_id, "-R", REPO, "-n", name, "-D", str(folder))
            digest = hashlib.sha256((folder / name).read_bytes()).hexdigest()
            (folder / f"{name}.sha256").write_text(f"{digest}  {name}\n")
            files += [str(folder / name), str(folder / f"{name}.sha256")]
        (self.work / "notes.md").write_text(self.body)
        if not found:
            run("gh", "release", "create", self.tag, "-R", REPO, "--verify-tag", "--draft", "--title", self.title,
                "--notes-file", str(self.work / "notes.md"))
        run("gh", "release", "upload", self.tag, "-R", REPO, "--clobber", "install.sh", *files)
        run("gh", "release", "edit", self.tag, "-R", REPO, "--draft=false", "--latest")

    def in_maven(self):
        for a in ARTIFACTS:
            base = f"{MAVEN}/com/frostwire/{a}"
            jar, digest = (get(f"{base}/{self.version}/{a}-{self.version}.jar{end}") for end in ("", ".sha1"))
            if not jar or not digest or hashlib.sha1(jar).hexdigest() != digest.decode().strip():
                return False
            if newest(get(f"{base}/maven-metadata.xml")) != self.version:
                return False
        return True

    def maven(self):
        if self.in_maven():
            return None
        if not self.go:
            return f"publish {' and '.join(ARTIFACTS)} to {MAVEN}"
        self.confirm("Publish the jars (permanent)")
        run("make", "client-publish", f"DEST={self.dest}", f"URL={MAVEN}")
        wait_for(self.in_maven, f"{MAVEN} doesn't serve {self.version}")

    def on_website(self):
        return offered((get(DOWNLOADS) or b"").decode("utf-8", "replace"), self.version)

    def website(self):
        if self.on_website():
            return None
        if not self.go:
            return f"wait for {DOWNLOADS} to offer {self.version}"
        wait_for(self.on_website, f"{DOWNLOADS} doesn't offer {self.version}: see icebaseVersion.php in frostwire-cloud")

    def blog(self):
        current = run("gh", "release", "view", self.tag, "-R", REPO, "--json", "body", "--jq", ".body", check=False)
        if "https://blog.frostwire.com/" in current:
            return None
        if not self.go:
            return "publish the blog post with its Post to X buttons and link it from the GitHub release"
        self.confirm("Publish the blog post")
        spec = importlib.util.spec_from_file_location("blog", ROOT.parent / "frostwire-jlibtorrent/tools/release.py")
        blog = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(blog)
        self.work.mkdir(parents=True, exist_ok=True)
        slug = "icebase-" + self.version.replace(".", "-")
        try:
            post = blog.wordpress("posts/slug:" + slug)
        except blog.urllib.error.HTTPError as error:
            require(error.code == 404, f"WordPress answered {error.code}")
            image = self.work / f"{slug}.png"
            image.with_suffix(".svg").write_text(card(self.title, self.version))
            run("rsvg-convert", "-o", str(image), str(image.with_suffix(".svg")))
            post = blog.wordpress("posts/new", dict(title=self.title, content=blog.markdown_html(self.body), slug=slug,
                                                    status="publish", featured_image=blog.upload_media(image)["ID"]))
        url = post["URL"].replace("http://", "https://", 1)
        require(post["status"] == "publish" and url.startswith("https://blog.frostwire.com/"), f"Look at the post: {url}")
        run(str(blog.x_share_tool()), "post", str(post["ID"]), "--apply")
        blog.page_loads(url)
        (self.work / "notes.md").write_text(with_link(self.body, self.title, url))
        run("gh", "release", "edit", self.tag, "-R", REPO, "--notes-file", str(self.work / "notes.md"))
        print(url)


def main(args):
    versions = [a for a in args if a != "--go"]
    require(len(versions) == 1 and re.fullmatch(r"\d+\.\d+\.\d+", versions[0]), "usage: release.py 1.2.0 [--go]")
    release, left = Release(versions[0], "--go" in args), 0
    for name in STEPS:
        todo = getattr(release, "tag_step" if name == "tag" else name)()
        print(f"{'todo' if todo else 'done'}  {name:8} {todo or ''}".rstrip(), flush=True)
        left += bool(todo)
    print(f"\n{left} left. GO=1 does them." if left else f"\nIcebase {versions[0]} is released everywhere.")


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except Stop as stop:
        sys.exit(f"release stopped: {stop}")
