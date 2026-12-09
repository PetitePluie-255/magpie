#!/usr/bin/env python3
"""Plan a release from official metadata and write the Android update feed."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.error
import urllib.request

UPSTREAM = "yetone/magpie-releases"

def api(path, missing=False):
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "magpie-android-build"}
    if os.environ.get("GH_TOKEN"):
        headers["Authorization"] = "Bearer " + os.environ["GH_TOKEN"]
    try:
        with urllib.request.urlopen(urllib.request.Request("https://api.github.com/" + path, headers=headers), timeout=45) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        if missing and error.code == 404:
            return None
        raise

def release_url(url, repository):
    prefix = "https://github.com/" + repository + "/releases/download/"
    if not url.startswith(prefix) or "?" in url or "#" in url:
        raise ValueError("Asset must belong to the expected release repository")
    return url

def official_core(release):
    version = release["tag_name"]
    if release.get("draft") or release.get("prerelease") or not re.fullmatch(r"v\d+(?:\.\d+){2,3}", version):
        raise ValueError("Expected an official stable upstream version")
    asset = next(a for a in release["assets"] if a["name"] == "magpie-cli-android-arm64")
    digest = asset.get("digest", "")
    if not re.fullmatch(r"sha256:[a-f0-9]{64}", digest):
        raise ValueError("Upstream asset has no verifiable SHA-256")
    expected = f"https://github.com/{UPSTREAM}/releases/download/{version}/magpie-cli-android-arm64"
    if asset["browser_download_url"] != expected or not 0 < asset["size"] < 300_000_000:
        raise ValueError("Unexpected official Android asset")
    return {"version": version, "sha256": digest[7:], "url": expected, "size": asset["size"]}

def needs_build(previous, core, source):
    return not previous or previous.get("upstreamSha256") != core["sha256"] or previous.get("sourceTree") != source

def embedded_feed(release):
    body = release.get("body") or ""
    start, end = "<!-- magpie-android-update\n", "\n-->"
    if start not in body:
        return None
    encoded = body.split(start, 1)[1].split(end, 1)
    if len(encoded) != 2:
        raise ValueError("Incomplete Android release metadata")
    return json.loads(encoded[0])

def plan(args):
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", args.repository):
        raise ValueError("Invalid fork repository")
    version = os.environ.get("UPSTREAM_VERSION", "").strip()
    if version and not re.fullmatch(r"v\d+(?:\.\d+){2,3}", version):
        raise ValueError("Invalid upstream version")
    release = api(f"repos/{UPSTREAM}/releases/" + ("tags/" + version if version else "latest"))
    core = official_core(release)
    trees = subprocess.check_output(["git", "rev-parse", "HEAD:android", "HEAD:.github/workflows/android-apk.yml"], text=True)
    source = hashlib.sha256(trees.encode()).hexdigest()
    latest = api(f"repos/{args.repository}/releases/latest", missing=True)
    previous = embedded_feed(latest) if latest else None
    count = int(os.environ["GITHUB_RUN_NUMBER"])
    if not 1 <= count < 2_000_000_000:
        raise ValueError("Invalid workflow run number")
    core.update({"build": args.force or needs_build(previous, core, source), "sourceTree": source,
                 "repository": args.repository, "appVersionCode": 1_000_000 + count,
                 "appVersionName": "0.1.1-r" + str(count),
                 "releaseTag": "android-" + core["version"] + "-r" + str(count)})
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(core, indent=2) + "\n")
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a") as out:
            for key in ["build", "appVersionCode", "appVersionName", "releaseTag"]:
                out.write(key + "=" + str(core[key]).lower() + "\n")
    print("Upstream", core["version"], "—", "build required" if core["build"] else "already published")

def manifest(args):
    plan = json.loads(args.plan.read_text())
    digest = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    base = f"https://github.com/{plan['repository']}/releases/download/{plan['releaseTag']}/"
    result = {"schemaVersion": 1, "packageName": "ai.magpie.android", "abi": "arm64-v8a", "minSdk": 26,
              "versionCode": plan["appVersionCode"], "versionName": plan["appVersionName"],
              "coreVersion": plan.get("builtCoreVersion", plan["version"]), "upstreamSha256": plan.get("officialSha256", plan["sha256"]),
              "sourceTree": plan["sourceTree"], "sourceRevision": os.environ["GITHUB_SHA"],
              "apkUrl": base + args.apk.name, "sha256": digest, "size": args.apk.stat().st_size}
    if plan.get("coreSourceRevision"):
        result.update(coreSourceRevision=plan["coreSourceRevision"], coreSha256=plan["sha256"])
    args.output.write_text(json.dumps(result, indent=2) + "\n")
    args.output.with_name("SHA256SUMS").write_text(digest + "  " + args.apk.name + "\n")
    args.output.with_name("release-notes.md").write_text(
        f"Android ARM64 · Android 8.0+\n\nUpstream core: `{plan['version']}`\n\n"
        + (f"Android source patch: structured search citations (`{plan['builtCoreVersion']}`).\n\n" if plan.get("builtCoreVersion") else "") +
        "Standalone community APK; no Root or Termux required. Agents are visible by default. "
        "APK updates come from this repository; core self-updates are disabled.\n\n"
        "DSH Go: add an OpenAI-compatible provider at `http://127.0.0.1:3425/v1`, "
        "key `magpie`, then fetch and select a model. Keep Magpie running.\n\n"
        "Signed APK and SHA-256 verified in CI. Runtime compatibility with each new upstream "
        "core is not automatically verified on a device.\n\n"
        "<!-- magpie-android-update\n" + json.dumps(result) + "\n-->\n")

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    check = commands.add_parser("plan")
    check.add_argument("--repository", required=True)
    check.add_argument("--force", action="store_true")
    check.add_argument("--output", type=Path, required=True)
    feed = commands.add_parser("manifest")
    feed.add_argument("--plan", type=Path, required=True)
    feed.add_argument("--apk", type=Path, required=True)
    feed.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    plan(args) if args.command == "plan" else manifest(args)
