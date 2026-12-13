#!/usr/bin/env python3
"""Verify and package the pinned Android Bun in the APK's executable directory."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent
TARGET = ROOT / "app/src/main/jniLibs/arm64-v8a/libbun.so"


def read_lock(path=ROOT / "bun.json"):
    lock = json.loads(path.read_text())
    if not re.fullmatch(r"\d+\.\d+\.\d+", lock["version"]):
        raise ValueError("Invalid Bun version")
    expected = ("https://github.com/oven-sh/bun/releases/download/bun-v" +
                lock["version"] + "/bun-linux-aarch64-android.zip")
    if lock["url"] != expected or lock["member"] != "bun-linux-aarch64-android/bun":
        raise ValueError("Bun must be the official Android ARM64 release")
    for field in ("archiveSha256", "sha256"):
        if not re.fullmatch(r"[a-f0-9]{64}", lock[field]):
            raise ValueError("Invalid Bun checksum: " + field)
    return lock


def matches(path, digest):
    return path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest() == digest


def verify_bun(path=TARGET, lock=None):
    lock = read_lock() if lock is None else lock
    if not matches(path, lock["sha256"]):
        raise ValueError("Bundled Bun SHA-256 mismatch; run python3 android/fetch_bun.py")


def install_archive(archive, target, lock):
    if not matches(archive, lock["archiveSha256"]):
        raise ValueError("Bun archive SHA-256 mismatch")
    # Read one named member, never extract archive-supplied paths or links.
    with zipfile.ZipFile(archive) as z:
        binary = z.read(lock["member"])
    if hashlib.sha256(binary).hexdigest() != lock["sha256"]:
        raise ValueError("Bun executable SHA-256 mismatch")
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="bun-stage-", dir=target.parent) as folder:
        staged = Path(folder) / "libbun.so"
        staged.write_bytes(binary)
        staged.chmod(0o755)
        os.replace(staged, target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mirror", help="Optional download mirror prefix; pinned checksums remain required")
    args = parser.parse_args()
    lock = read_lock()
    if not matches(TARGET, lock["sha256"]):
        (ROOT / ".local").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="bun-download-", dir=ROOT / ".local") as folder:
            archive = Path(folder) / "bun.zip"
            url = args.mirror.rstrip("/") + "/" + lock["url"] if args.mirror else lock["url"]
            with urllib.request.urlopen(url, timeout=60) as response, archive.open("wb") as out:
                shutil.copyfileobj(response, out)
            install_archive(archive, TARGET, lock)
    verify_bun(TARGET, lock)
    print("Verified bundled Android Bun", lock["version"], lock["sha256"])


if __name__ == "__main__":
    main()
