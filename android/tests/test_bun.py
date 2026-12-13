import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("fetch_bun", ROOT / "fetch_bun.py")
bun = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bun)


class BundledBunTests(unittest.TestCase):
    def test_verified_archive_installs_only_named_executable(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            archive = folder / "bun.zip"
            binary = b"Android ARM64 executable fixture"
            with zipfile.ZipFile(archive, "w") as z:
                z.writestr("bun-linux-aarch64-android/bun", binary)
                z.writestr("../outside", b"must not be extracted")
            lock = {**bun.read_lock(), "archiveSha256": hashlib.sha256(archive.read_bytes()).hexdigest(),
                    "sha256": hashlib.sha256(binary).hexdigest()}
            target = folder / "native/libbun.so"
            bun.install_archive(archive, target, lock)
            bun.verify_bun(target, lock)
            self.assertEqual(target.read_bytes(), binary)
            self.assertEqual(target.stat().st_mode & 0o777, 0o755)
            self.assertFalse((folder / "outside").exists())
            target.write_bytes(b"corrupt")
            with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                bun.verify_bun(target, lock)

    def test_bad_archive_or_executable_keeps_previous_runtime(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            archive, target = folder / "bun.zip", folder / "libbun.so"
            target.write_bytes(b"previous verified runtime")
            with zipfile.ZipFile(archive, "w") as z:
                z.writestr("bun-linux-aarch64-android/bun", b"wrong executable")
            lock = bun.read_lock()
            for archive_hash in ("0" * 64, hashlib.sha256(archive.read_bytes()).hexdigest()):
                with self.subTest(archive_hash=archive_hash):
                    with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                        bun.install_archive(archive, target, {**lock, "archiveSha256": archive_hash})
                    self.assertEqual(target.read_bytes(), b"previous verified runtime")

    def test_lock_rejects_wrong_platform_source_and_unpinned_hashes(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "bun.json"
            lock = bun.read_lock()
            for field, value in (("url", lock["url"].replace("oven-sh", "someone")),
                                 ("member", "bun-linux-aarch64/bun"), ("sha256", ""),
                                 ("archiveSha256", "not-a-hash"), ("version", "latest")):
                with self.subTest(field=field):
                    path.write_text(json.dumps({**lock, field: value}))
                    with self.assertRaises(ValueError):
                        bun.read_lock(path)


if __name__ == "__main__":
    unittest.main()
