#!/usr/bin/env python3
"""Build the official release source with the Android search compatibility overlay."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from patch_core import integrate_search_citations

ROOT = Path(__file__).resolve().parent


def run_stages(args, source):
    plan = json.loads(args.lock.read_text())
    version = plan["version"]
    if not re.fullmatch(r"v\d+(?:\.\d+){2,3}", version):
        raise SystemExit("Expected a stable official release tag")
    core = ROOT / "app/src/main/jniLibs/arm64-v8a/libmagpie.so"
    if args.stage in ("all", "prepare"):
        if "officialSha256" in plan:
            raise SystemExit("Prepare requires the original official release lock")
        if hashlib.sha256(core.read_bytes()).hexdigest() != plan["sha256"]:
            raise SystemExit("Verify the official binary before building its patched replacement")
        if source.exists():
            raise SystemExit(f"Source directory already exists: {source}")
        subprocess.run(["git", "clone", "--depth", "1", "--branch", version,
                        "https://github.com/yetone/magpie.git", str(source)], check=True)
        patch = ROOT / "core-patches/search-citations.patch"
        subprocess.run(["git", "apply", "--check", str(patch)], cwd=source, check=True)
        subprocess.run(["git", "apply", str(patch)], cwd=source, check=True)
        integrate_search_citations(source)
        print("Prepared search integration for", version, flush=True)
    if args.stage in ("all", "test"):
        subprocess.run(["go", "test", "-tags", "nogui", "./internal/gateway", "-run",
                        "ArkCitationResults|CitationBoundaries|ResponsesSearch|ResponsesItem|Offsetless|Whole", "-count=1"],
                       cwd=source, check=True)
        print("Search compatibility regressions passed", flush=True)
    if args.stage in ("all", "build"):
        revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=source, text=True).strip()
        tagged = subprocess.check_output(["git", "rev-parse", version + "^{commit}"], cwd=source, text=True).strip()
        if revision != tagged:
            raise SystemExit("Source HEAD differs from the planned release tag")
        built_version = version.removeprefix("v") + "-android.search1"
        # A failed compile must never replace the previously verified core.
        with tempfile.TemporaryDirectory(prefix="core-binary-", dir=ROOT / ".local") as folder:
            binary = Path(folder) / "magpie-android"
            env = dict(os.environ, CGO_ENABLED="0", GOOS="android", GOARCH="arm64")
            subprocess.run(["go", "build", "-tags", "nogui", "-trimpath", "-ldflags",
                            "-s -w -X main.version=" + built_version, "-o", str(binary), "."],
                           cwd=source, env=env, check=True)
            plan.update(officialSha256=plan.get("officialSha256", plan["sha256"]), builtCoreVersion=built_version,
                        coreSourceRevision=revision, sha256=hashlib.sha256(binary.read_bytes()).hexdigest(),
                        size=binary.stat().st_size)
            shutil.copyfile(binary, core)
            args.output.parent.mkdir(parents=True, exist_ok=True)
            args.output.write_text(json.dumps(plan, indent=2) + "\n")
        print("Built patched Android core", built_version, "from", revision, flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--lock", type=Path, required=True)
    parser.add_argument("--output", type=Path, default=ROOT / ".local/patched-core.json")
    parser.add_argument("--stage", choices=("all", "prepare", "test", "build"), default="all")
    parser.add_argument("--source-dir", type=Path, default=ROOT / ".local/core-source")
    args = parser.parse_args()
    (ROOT / ".local").mkdir(exist_ok=True)
    if args.stage == "all":
        with tempfile.TemporaryDirectory(prefix="core-source-", dir=ROOT / ".local") as folder:
            run_stages(args, Path(folder) / "source")
    else:
        run_stages(args, args.source_dir.resolve())


if __name__ == "__main__":
    main()
