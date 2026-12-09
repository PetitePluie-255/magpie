#!/usr/bin/env python3
"""Build the official release's source with the Android search compatibility patch."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--lock", type=Path, required=True)
    parser.add_argument("--output", type=Path, default=ROOT / ".local/patched-core.json")
    args = parser.parse_args()
    plan = json.loads(args.lock.read_text())
    version = plan["version"]
    if not re.fullmatch(r"v\d+(?:\.\d+){2,3}", version):
        raise SystemExit("Expected a stable official release tag")
    core = ROOT / "app/src/main/jniLibs/arm64-v8a/libmagpie.so"
    if hashlib.sha256(core.read_bytes()).hexdigest() != plan["sha256"]:
        raise SystemExit("Verify the official binary before building its patched replacement")
    local = ROOT / ".local"
    local.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="core-source-", dir=local) as folder:
        source = Path(folder) / "source"
        subprocess.run(["git", "clone", "--depth", "1", "--branch", version,
                        "https://github.com/yetone/magpie.git", str(source)], check=True)
        revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=source, text=True).strip()
        patch = ROOT / "core-patches/search-citations.patch"
        subprocess.run(["git", "apply", "--check", str(patch)], cwd=source, check=True)
        subprocess.run(["git", "apply", str(patch)], cwd=source, check=True)
        subprocess.run(["go", "test", "-tags", "nogui", "./internal/gateway", "-run",
                        "ArkCitationResults|CitationBoundaries|ResponsesSearch|Offsetless|Whole", "-count=1"],
                       cwd=source, check=True)
        built_version = version.removeprefix("v") + "-android.search1"
        binary = Path(folder) / "magpie-android"
        env = dict(os.environ, CGO_ENABLED="0", GOOS="android", GOARCH="arm64")
        subprocess.run(["go", "build", "-tags", "nogui", "-trimpath", "-ldflags",
                        "-s -w -X main.version=" + built_version, "-o", str(binary), "."],
                       cwd=source, env=env, check=True)
        plan.update(officialSha256=plan["sha256"], builtCoreVersion=built_version,
                    coreSourceRevision=revision, sha256=hashlib.sha256(binary.read_bytes()).hexdigest(),
                    size=binary.stat().st_size)
        shutil.copyfile(binary, core)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(plan, indent=2) + "\n")
    print("Built patched Android core", built_version, "from", revision)


if __name__ == "__main__":
    main()
