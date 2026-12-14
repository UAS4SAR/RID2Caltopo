"""Offline tests for tools/btrx-firmware/fetch.py (fake `gh`, no network). Run: python3 -m unittest discover -s tools/btrx-firmware/tests"""
import hashlib, importlib.util, json, os, stat, sys, tempfile, unittest, zipfile
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("fetch", os.path.join(HERE, "..", "fetch.py"))
fetch = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fetch)

COMMIT = "223499efb0f633595f67d54da5b3d0112ce0e7b2"


def make_zip(path, text=b"fw"):
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("firmware.bin", text)


class FetchTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.assets = os.path.join(self.tmp, "assets")
        os.makedirs(self.assets)
        self.release_dir = os.path.join(self.tmp, "rel")
        os.makedirs(self.release_dir)
        self.zipname = "btrx-rak4631-223499e-0x0119-bno055-dfu.zip"
        make_zip(os.path.join(self.release_dir, self.zipname))
        self.sha = hashlib.sha256(open(os.path.join(self.release_dir, self.zipname), "rb").read()).hexdigest()
        self.write_sums(self.sha)
        self.tag = "fw-v0.1.5"
        self.commit = COMMIT
        self.names = None
        self.fail_gh = False
        self.bin = os.path.join(self.tmp, "bin")
        os.makedirs(self.bin)
        self.write_gh()
        self.patches = [
            mock.patch.object(fetch, "DIR", self.assets),
            mock.patch.object(fetch, "ZIP", os.path.join(self.assets, "btrx-rak4631-dfu.zip")),
            mock.patch.object(fetch, "MAN", os.path.join(self.assets, "manifest.json")),
            mock.patch.dict(os.environ, {"PATH": self.bin}),
        ]
        for p in self.patches:
            p.start()

    def tearDown(self):
        for p in self.patches:
            p.stop()

    def write_sums(self, sha):
        with open(os.path.join(self.release_dir, "SHA256SUMS"), "w") as f:
            f.write("%s  %s\n" % (sha, self.zipname))

    def write_gh(self):
        cfg = {"rel": self.release_dir, "state": self.tmp}
        with open(os.path.join(self.tmp, "cfg.json"), "w") as f:
            json.dump(cfg, f)
        script = '#!' + sys.executable + r'''
import json, os, shutil, sys
cfg = json.load(open(%r))
st = json.load(open(os.path.join(cfg["state"], "state.json")))
a = sys.argv[1:]
if st.get("fail"):
    sys.stderr.write("gh: HTTP 401: Bad credentials\n"); sys.exit(1)
if a[0] == "api":
    path = a[-1]
    if path.endswith("releases/latest"):
        names = st["names"]
        print(json.dumps({"tag_name": st["tag"], "draft": False, "prerelease": st.get("pre", False),
                          "assets": [{"name": n} for n in names]}))
    elif "/git/ref/tags/" in path:
        print(json.dumps({"object": {"type": "tag", "sha": "aaaa"}}))
    elif "/git/tags/" in path:
        print(json.dumps({"object": {"type": "commit", "sha": st["commit"]}}))
    sys.exit(0)
if a[0] == "release" and a[1] == "download":
    n = a[a.index("-p") + 1]; d = a[a.index("-D") + 1]
    shutil.copy(os.path.join(cfg["rel"], n), os.path.join(d, n)); sys.exit(0)
sys.exit(2)
''' % os.path.join(self.tmp, "cfg.json")
        p = os.path.join(self.bin, "gh")
        with open(p, "w") as f:
            f.write(script)
        os.chmod(p, os.stat(p).st_mode | stat.S_IEXEC)
        self.save_state()

    def save_state(self):
        names = self.names if self.names is not None else [self.zipname, "SHA256SUMS"]
        with open(os.path.join(self.tmp, "state.json"), "w") as f:
            json.dump({"tag": self.tag, "commit": self.commit, "names": names, "fail": self.fail_gh}, f)

    def manifest(self):
        return json.load(open(os.path.join(self.assets, "manifest.json")))

    def zip_sha(self):
        return hashlib.sha256(open(os.path.join(self.assets, "btrx-rak4631-dfu.zip"), "rb").read()).hexdigest()

    def run_main(self, *args):
        return fetch.main(list(args))

    def test_fetch_writes_zip_and_manifest(self):
        self.assertEqual(self.run_main(), 0)
        m = self.manifest()
        self.assertEqual(m["tag"], "fw-v0.1.5")
        self.assertEqual(m["fwBuild"], "0x0119")
        self.assertEqual(m["sha7"], "223499e")
        self.assertEqual(m["sha256"], self.sha)
        self.assertEqual(m["size"], os.path.getsize(os.path.join(self.assets, "btrx-rak4631-dfu.zip")))
        self.assertTrue(m["fetchedAt"])
        self.assertEqual(self.zip_sha(), self.sha)
        self.assertEqual(self.run_main("--check"), 0)
        self.assertEqual(self.run_main("--mode", "release", "--check"), 0)

    def test_same_release_again_leaves_manifest_untouched(self):
        self.run_main()
        before = open(os.path.join(self.assets, "manifest.json")).read()
        self.assertEqual(self.run_main(), 0)
        self.assertEqual(open(os.path.join(self.assets, "manifest.json")).read(), before)

    def test_sha_mismatch_is_rejected(self):
        self.write_sums("0" * 64)
        self.assertEqual(self.run_main(), 1)
        self.assertFalse(os.path.exists(os.path.join(self.assets, "manifest.json")))

    def test_asset_sha7_must_match_tag_commit(self):
        self.commit = "ffffffff" + COMMIT[8:]
        self.save_state()
        self.assertEqual(self.run_main(), 1)

    def test_untagged_release_is_rejected(self):
        self.tag = "nightly-2026"
        self.save_state()
        self.assertEqual(self.run_main(), 1)

    def test_no_downgrade(self):
        self.run_main()
        m = self.manifest(); m["fwBuild"] = "0x0120"
        json.dump(m, open(os.path.join(self.assets, "manifest.json"), "w"))
        self.assertEqual(self.run_main(), 1)
        self.assertEqual(self.manifest()["fwBuild"], "0x0120")

    def test_upgrade_is_taken(self):
        self.run_main()
        m = self.manifest(); m["fwBuild"] = "0x0113"
        json.dump(m, open(os.path.join(self.assets, "manifest.json"), "w"))
        self.assertEqual(self.run_main(), 0)
        self.assertEqual(self.manifest()["fwBuild"], "0x0119")

    def test_missing_sums_is_rejected(self):
        self.names = [self.zipname]
        self.save_state()
        self.assertEqual(self.run_main(), 1)

    def seed_bundled(self):
        self.run_main()

    def test_auth_failure_release_fails_debug_keeps_asset(self):
        self.seed_bundled()
        self.fail_gh = True
        self.save_state()
        self.assertEqual(self.run_main("--mode", "release"), 1)
        self.assertEqual(self.run_main("--mode", "debug"), 0)
        self.assertEqual(self.zip_sha(), self.sha)

    def test_no_gh_release_fails_debug_warns(self):
        self.seed_bundled()
        with mock.patch.dict(os.environ, {"PATH": self.tmp}):
            self.assertEqual(self.run_main("--mode", "release"), 1)
            self.assertEqual(self.run_main("--mode", "debug"), 0)

    def test_debug_without_usable_asset_fails(self):
        self.fail_gh = True
        self.save_state()
        self.assertEqual(self.run_main("--mode", "debug"), 1)

    def test_check_detects_tampered_zip(self):
        self.seed_bundled()
        make_zip(os.path.join(self.assets, "btrx-rak4631-dfu.zip"), b"other")
        self.assertEqual(self.run_main("--check"), 1)

    def test_release_check_requires_fetched_manifest(self):
        self.seed_bundled()
        m = self.manifest(); del m["fetchedAt"]
        with open(os.path.join(self.assets, "manifest.json"), "w") as f:
            json.dump(m, f)
        self.assertEqual(self.run_main("--check"), 0)
        self.assertEqual(self.run_main("--mode", "release", "--check"), 1)


if __name__ == "__main__":
    unittest.main()
