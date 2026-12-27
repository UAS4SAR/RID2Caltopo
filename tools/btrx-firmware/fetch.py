#!/usr/bin/env python3
"""Fetch the latest tagged btrx pod firmware from the private GitHub release and bundle it.

  tools/btrx-firmware/fetch.py                  fetch + verify + write (forward only)
  tools/btrx-firmware/fetch.py --mode debug     same, but a network/auth/tool failure only warns and keeps the existing asset
  tools/btrx-firmware/fetch.py --check          offline: bundled zip matches manifest.json (CI)
  tools/btrx-firmware/fetch.py --mode release --check   offline: also require a fetched manifest that is not older than nothing; see below

Writes app/src/main/assets/btrx-firmware/{btrx-rak4631-dfu.zip,manifest.json}. Both apps read that folder.
Auth: `gh` (logged in) or GH_TOKEN. Tokens are never written to files or printed.
"""
import hashlib, json, os, re, shutil, subprocess, sys, tempfile, zipfile
from datetime import datetime, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DIR = os.path.join(ROOT, "app/src/main/assets/btrx-firmware")
ZIP = os.path.join(DIR, "btrx-rak4631-dfu.zip")
MAN = os.path.join(DIR, "manifest.json")
REPO = os.environ.get("BTRX_FW_REPO", "UAS4SAR/btrx")
ASSET_RE = re.compile(r"^btrx-rak4631-([0-9a-f]{7})-(0x[0-9A-Fa-f]+)-bno055-dfu\.zip$")
TAG_RE = re.compile(r"^fw-v\d+\.\d+\.\d+$")


class Fail(Exception):
    pass


class SoftFail(Fail):
    """Network, auth or missing tool: debug builds may warn and keep the existing asset."""


def log(msg):
    print("btrx-firmware: " + msg, flush=True)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def read_manifest():
    try:
        with open(MAN) as f:
            return json.load(f)
    except FileNotFoundError:
        return None
    except Exception as e:
        raise Fail("manifest.json is unreadable: %s" % e)


def build_int(b):
    try:
        return int(str(b), 16) if str(b).lower().startswith("0x") else int(str(b))
    except Exception:
        raise Fail("bad firmware build %r" % b)


def check(strict_fetched=False):
    if not (os.path.isfile(ZIP) and os.path.isfile(MAN)):
        raise Fail("missing %s/{btrx-rak4631-dfu.zip,manifest.json}; run tools/btrx-firmware/fetch.py" % DIR)
    m = read_manifest()
    if sha256(ZIP) != m.get("sha256"):
        raise Fail("bundled zip does not match manifest.json sha256")
    if not zipfile.is_zipfile(ZIP):
        raise Fail("bundled firmware is not a valid zip")
    if strict_fetched and not m.get("fetchedAt"):
        raise Fail("bundled firmware was not fetched from a GitHub release (no fetchedAt in manifest.json)")
    log("%s build %s sha256 %s... OK" % (m.get("tag"), m.get("fwBuild"), str(m.get("sha256"))[:12]))
    return m


def gh(args, binary_to=None):
    exe = shutil.which("gh")
    if not exe:
        raise SoftFail("gh is not installed; install it or use a machine with gh logged in")
    try:
        p = subprocess.run([exe] + args, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120)
    except subprocess.TimeoutExpired:
        raise SoftFail("gh timed out")
    if p.returncode != 0:
        err = p.stderr.decode("utf-8", "replace").strip().splitlines()
        raise SoftFail("gh %s failed: %s" % (args[0] + " " + args[1] if len(args) > 1 else args[0], err[-1] if err else "exit %d" % p.returncode))
    return p.stdout


def gh_json(path):
    out = gh(["api", "-H", "Accept: application/vnd.github+json", path])
    try:
        return json.loads(out)
    except Exception:
        raise Fail("unexpected answer from GitHub for %s" % path)


def tag_commit(tag):
    ref = gh_json("repos/%s/git/ref/tags/%s" % (REPO, tag))["object"]
    for _ in range(5):
        if ref["type"] == "commit":
            return ref["sha"]
        if ref["type"] != "tag":
            break
        ref = gh_json("repos/%s/git/tags/%s" % (REPO, ref["sha"]))["object"]
    raise Fail("tag %s does not point to a commit" % tag)


def same_tree(commit, sha7):
    """True when the asset's build commit differs from the tag commit but has the identical tree
    (fw-v0.1.9: tag ed6b799, build commit 24d502a, same tree). Any lookup failure is a mismatch."""
    try:
        a = gh_json("repos/%s/commits/%s" % (REPO, commit))["commit"]["tree"]["sha"]
        b = gh_json("repos/%s/commits/%s" % (REPO, sha7))["commit"]["tree"]["sha"]
    except Exception:
        return False
    return bool(a) and a == b


def fetch(mode):
    rel = gh_json("repos/%s/releases/latest" % REPO)
    tag = rel.get("tag_name", "")
    if rel.get("draft") or rel.get("prerelease"):
        raise Fail("latest release %s is a draft or prerelease; not bundled" % tag)
    if not TAG_RE.match(tag):
        raise Fail("latest release tag %r is not a fw-v* tag; untagged builds are never bundled" % tag)
    commit = tag_commit(tag)
    assets = {a["name"]: a for a in rel.get("assets", [])}
    zips = [(n, ASSET_RE.match(n)) for n in assets if ASSET_RE.match(n)]
    if len(zips) != 1:
        raise Fail("release %s has %d assets matching btrx-rak4631-<sha7>-0x<build>-bno055-dfu.zip; need exactly one" % (tag, len(zips)))
    name, mt = zips[0]
    sha7, build = mt.group(1), mt.group(2).lower()
    if not commit.startswith(sha7) and not same_tree(commit, sha7):
        raise Fail("%s does not carry %s's commit %s" % (name, tag, commit[:7]))
    if "SHA256SUMS" not in assets:
        raise Fail("release %s has no SHA256SUMS" % tag)

    cur = read_manifest()
    new_b = build_int(build)
    if cur and cur.get("fwBuild"):
        cur_b = build_int(cur["fwBuild"])
        if new_b < cur_b:
            raise Fail("release %s is build %s, older than the bundled %s; refusing to downgrade" % (tag, build, cur["fwBuild"]))

    tmp = tempfile.mkdtemp(prefix="btrx-fw-")
    try:
        for n in (name, "SHA256SUMS"):
            gh(["release", "download", tag, "-R", REPO, "-p", n, "-D", tmp, "--clobber"])
        sums = {}
        with open(os.path.join(tmp, "SHA256SUMS")) as f:
            for line in f:
                parts = line.split()
                if len(parts) >= 2:
                    sums[parts[-1].lstrip("*")] = parts[0].lower()
        want = sums.get(name)
        if not want:
            raise Fail("SHA256SUMS of %s has no line for %s" % (tag, name))
        src = os.path.join(tmp, name)
        got = sha256(src)
        if got != want:
            raise Fail("%s sha256 %s differs from SHA256SUMS %s" % (name, got, want))
        if not zipfile.is_zipfile(src):
            raise Fail("%s is not a valid zip" % name)
        if cur and cur.get("sha256") == got and os.path.isfile(ZIP) and sha256(ZIP) == got and cur.get("tag") == tag and cur.get("fetchedAt") and build_int(cur.get("fwBuild", "0")) == new_b:
            # Same firmware: keep the files (and fetchedAt) untouched so builds do not dirty the tree.
            check()
            log("bundled %s build %s is already the latest release; unchanged" % (tag, build))
            return
        os.makedirs(DIR, exist_ok=True)
        shutil.copyfile(src, ZIP + ".tmp")
        os.replace(ZIP + ".tmp", ZIP)
        man = {
            "fwBuild": build,
            "protocol": (cur or {}).get("protocol", 1),
            "tag": tag,
            "commit": commit,
            "sha7": sha7,
            "file": "btrx-rak4631-dfu.zip",
            "sha256": got,
            "size": os.path.getsize(ZIP),
            "fetchedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        }
        with open(MAN + ".tmp", "w") as f:
            json.dump(man, f, indent=2)
            f.write("\n")
        os.replace(MAN + ".tmp", MAN)
        log("bundled %s (build %s, commit %s, sha256 %s...)" % (tag, build, sha7, got[:12]))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    check()


def main(argv):
    mode = "release"
    mode_given = False
    do_check = False
    i = 0
    while i < len(argv):
        a = argv[i]
        if a == "--check":
            do_check = True
        elif a == "--mode":
            i += 1
            mode = argv[i] if i < len(argv) else ""
            mode_given = True
        elif a.startswith("--mode="):
            mode = a.split("=", 1)[1]
            mode_given = True
        else:
            print(__doc__)
            return 2
        i += 1
    if mode not in ("release", "debug"):
        print("btrx-firmware: --mode must be release or debug", file=sys.stderr)
        return 2
    try:
        if do_check:
            check(strict_fetched=(mode == "release" and mode_given))
        else:
            fetch(mode)
        return 0
    except SoftFail as e:
        if mode == "debug" and not do_check:
            try:
                check()
                log("WARNING: could not fetch the latest firmware (%s); keeping the bundled firmware" % e)
                return 0
            except Fail as e2:
                print("btrx-firmware: ERROR: could not fetch (%s) and the bundled firmware is not usable (%s)" % (e, e2), file=sys.stderr)
                return 1
        print("btrx-firmware: ERROR: %s" % e, file=sys.stderr)
        return 1
    except Fail as e:
        print("btrx-firmware: ERROR: %s" % e, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
