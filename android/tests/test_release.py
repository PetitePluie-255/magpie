import argparse
import copy
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("release", ROOT / "release.py")
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)

class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.fixture = json.loads((ROOT / "tests/fixtures/upstream-release.json").read_text())

    def test_official_asset_uses_vendor_digest(self):
        core = release.official_core(self.fixture)
        self.assertEqual(core["version"], "v0.1.5194")
        self.assertEqual(core["sha256"], self.fixture["assets"][0]["digest"][7:])

    def test_unverifiable_or_wrong_assets_are_rejected(self):
        for field, value in [("digest", ""), ("digest", "sha256:not-a-hash"), ("size", 0),
                             ("browser_download_url", "https://github.com/untrusted/fork/releases/download/v0.1.5194/core")]:
            with self.subTest(field=field, value=value):
                bad = copy.deepcopy(self.fixture)
                bad["assets"][0][field] = value
                with self.assertRaises(ValueError): release.official_core(bad)

    def test_stable_releases_only(self):
        for field, value in [("prerelease", True), ("draft", True), ("tag_name", "v1.0.0\nmalicious")]:
            bad = copy.deepcopy(self.fixture)
            bad[field] = value
            with self.assertRaises(ValueError): release.official_core(bad)

    def test_unchanged_release_is_skipped(self):
        core = release.official_core(self.fixture)
        previous = {"upstreamSha256": core["sha256"], "sourceTree": "same-source"}
        self.assertFalse(release.needs_build(previous, core, "same-source"))
        self.assertTrue(release.needs_build(previous, core, "new-source"))
        self.assertTrue(release.needs_build(previous, {**core, "sha256": "new-core"}, "same-source"))
        self.assertTrue(release.needs_build(None, core, "same-source"))

    def test_release_url_does_not_cross_repository_or_scheme(self):
        good = "https://github.com/owner/magpie/releases/download/android-v1/app.apk"
        self.assertEqual(release.release_url(good, "owner/magpie"), good)
        for bad in [good.replace("https:", "http:"), good.replace("github.com/", "github.com.attacker/"), good+"?redirect=evil"]:
            with self.assertRaises(ValueError): release.release_url(bad, "owner/magpie")

    def test_metadata_round_trips_in_release_body(self):
        self.assertIsNone(release.embedded_feed({"body": "ordinary release notes"}))
        self.assertEqual(release.embedded_feed({"body": '<!-- magpie-android-update\n{"versionCode":2}\n-->'}), {"versionCode": 2})
        with self.assertRaises(ValueError): release.embedded_feed({"body": "<!-- magpie-android-update\n{}"})
        with self.assertRaises(ValueError): release.embedded_feed({"body": "<!-- magpie-android-update\nnot-json\n-->"})

    def test_manifest_matches_built_apk_and_embedded_feed(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            apk = folder / "Magpie-Mobile-arm64.apk"
            apk.write_bytes(b"local binary fixture for digest verification")
            plan = {**release.official_core(self.fixture), "repository": "owner/magpie", "releaseTag": "android-v0.1.5194-r5", "appVersionCode": 1000005, "appVersionName": "0.1.1-r5", "sourceTree": "source-fixture"}
            lock = folder / "core.json"
            lock.write_text(json.dumps(plan))
            output = folder / "android-update.json"
            with patch.dict(os.environ, {"GITHUB_SHA": "source-commit"}):
                release.manifest(argparse.Namespace(plan=lock, apk=apk, output=output))
            feed = json.loads(output.read_text())
            self.assertEqual(feed["sha256"], hashlib.sha256(apk.read_bytes()).hexdigest())
            self.assertEqual(feed["size"], apk.stat().st_size)
            self.assertEqual(feed["versionCode"], 1000005)
            self.assertEqual(feed, release.embedded_feed({"body": output.with_name("release-notes.md").read_text()}))

    def test_plan_stays_network_free_in_tests_and_skips_existing_build(self):
        core = release.official_core(self.fixture)
        source = hashlib.sha256(b"android-tree\nworkflow-tree\n").hexdigest()
        prior = {"body": "<!-- magpie-android-update\n" + json.dumps({"upstreamSha256": core["sha256"], "sourceTree": source}) + "\n-->"}
        with tempfile.TemporaryDirectory() as folder, patch.object(release, "api", side_effect=[self.fixture, prior]), patch.object(release.subprocess, "check_output", return_value="android-tree\nworkflow-tree\n"), patch.dict(os.environ, {"GITHUB_RUN_NUMBER": "7", "UPSTREAM_VERSION": "", "GITHUB_OUTPUT": ""}), patch.object(release.urllib.request, "urlopen", side_effect=AssertionError("Tests must not use the network")):
            output = Path(folder) / "core.json"
            release.plan(argparse.Namespace(repository="owner/magpie", force=False, output=output))
            plan = json.loads(output.read_text())
            self.assertFalse(plan["build"])
            self.assertEqual(plan["appVersionCode"], 1000007)

    def test_patched_core_keeps_official_digest_for_update_tracking(self):
        official = release.official_core(self.fixture)
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            apk = directory / "app.apk"
            apk.write_bytes(b"patched APK")
            plan = {**official, "officialSha256": official["sha256"], "sha256": "a" * 64,
                    "builtCoreVersion": "0.1.5194-android.search1", "coreSourceRevision": "upstream-commit",
                    "repository": "owner/magpie", "releaseTag": "android-v0.1.5194-r8",
                    "appVersionCode": 1000008, "appVersionName": "0.1.1-r8", "sourceTree": "same-source"}
            lock = directory / "core.json"
            lock.write_text(json.dumps(plan))
            output = directory / "android-update.json"
            with patch.dict(os.environ, {"GITHUB_SHA": "fork-commit"}):
                release.manifest(argparse.Namespace(plan=lock, apk=apk, output=output))
            feed = json.loads(output.read_text())
            self.assertEqual(feed["upstreamSha256"], official["sha256"])
            self.assertEqual(feed["coreSha256"], "a" * 64)
            self.assertEqual(feed["coreVersion"], plan["builtCoreVersion"])
            self.assertFalse(release.needs_build(feed, official, "same-source"))

if __name__ == "__main__": unittest.main()
