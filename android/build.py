#!/usr/bin/env python3
"""Build a signed APK using Android SDK tools, with no Maven/Gradle download."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import zipfile
import sys
import re
import json
import xml.etree.ElementTree as ET
from fetch_bun import TARGET as BUN, verify_bun

ROOT = Path(__file__).resolve().parent
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
def version(path):
    return tuple(int(n) for n in re.findall(r"\d+", path.name))

TOOLS = SDK / "build-tools" / os.environ["ANDROID_BUILD_TOOLS"] if os.environ.get("ANDROID_BUILD_TOOLS") else max((SDK / "build-tools").iterdir(), key=version)
PLATFORM = SDK / "platforms" / os.environ["ANDROID_PLATFORM"] / "android.jar" if os.environ.get("ANDROID_PLATFORM") else max((SDK / "platforms").glob("android-*"), key=version) / "android.jar"
CORE_LOCK = json.loads(Path(os.environ.get("CORE_LOCK_PATH", str(ROOT / "core.json"))).read_text())
CORE_SHA = CORE_LOCK["sha256"]
CORE = ROOT / "app/src/main/jniLibs/arm64-v8a/libmagpie.so"
BUILD = ROOT / "build"
OUTPUT = Path(os.environ.get("APK_OUTPUT", str(ROOT / "dist/Magpie-Mobile-0.1.1-arm64.apk")))
KEY = Path(os.environ.get("APK_KEYSTORE", str(ROOT / ".local/preview.p12")))
KEY_PASSWORD = os.environ.get("APK_KEYSTORE_PASSWORD", "magpie-local-preview")
KEY_ALIAS = os.environ.get("APK_KEY_ALIAS", "magpie-mobile")
VERSION_CODE = int(os.environ.get("APP_VERSION_CODE", "2"))
VERSION_NAME = os.environ.get("APP_VERSION_NAME", "0.1.1-preview")
UPDATE_REPOSITORY = os.environ.get("UPDATE_REPOSITORY", "PetitePluie-255/magpie")
if not 1 <= VERSION_CODE < 2147483647 or not re.fullmatch(r"[A-Za-z0-9.+_-]{1,80}", VERSION_NAME):
    raise SystemExit("Invalid Android version")
if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", UPDATE_REPOSITORY):
    raise SystemExit("Invalid update repository")
APPLICATION_ID = os.environ.get("APPLICATION_ID", "ai.magpie.android")
if not re.fullmatch(r"ai\.magpie\.android(?:\.[a-z][a-z0-9_]*)*", APPLICATION_ID):
    raise SystemExit("APPLICATION_ID must be ai.magpie.android or a test variant under it")
ENV = dict(os.environ)
if not ENV.get("JAVA_HOME") and sys.platform == "darwin":
    ENV["JAVA_HOME"] = subprocess.check_output(["/usr/libexec/java_home", "-v", "17"], text=True).strip()
if ENV.get("JAVA_HOME"):
    ENV["PATH"] = ENV["JAVA_HOME"] + "/bin:" + ENV.get("PATH", "")

def run(*args):
    subprocess.run([str(a) for a in args], cwd=ROOT, env=ENV, check=True)

def main():
    if hashlib.sha256(CORE.read_bytes()).hexdigest() != CORE_SHA:
        raise SystemExit("Core SHA-256 differs from the official release lock.")
    verify_bun()
    if BUILD.exists():
        shutil.rmtree(BUILD)
    for part in ["compiled", "generated", "classes", "dex"]:
        (BUILD / part).mkdir(parents=True)
    src = ROOT / "app/src/main"
    generated = BUILD / "generated/ai/magpie/android/BuildInfo.java"
    generated.parent.mkdir(parents=True, exist_ok=True)
    fields = {"VERSION_NAME": VERSION_NAME, "CORE_VERSION": CORE_LOCK.get("builtCoreVersion", CORE_LOCK["version"]), "UPDATE_REPOSITORY": UPDATE_REPOSITORY}
    generated.write_text("package ai.magpie.android;\nfinal class BuildInfo {\n" + "".join(" static final String " + k + " = " + json.dumps(v) + ";\n" for k, v in fields.items()) + "}\n")
    run(TOOLS / "aapt2", "compile", "--dir", src / "res", "-o", BUILD / "compiled")
    run(TOOLS / "aapt2", "link", "-I", PLATFORM, "--manifest", src / "AndroidManifest.xml", "--custom-package", "ai.magpie.android", "--rename-manifest-package", APPLICATION_ID, "--replace-version", "--version-code", str(VERSION_CODE), "--version-name", VERSION_NAME, "--java", BUILD / "generated", "-o", BUILD / "resources.apk", *sorted((BUILD / "compiled").glob("*.flat")))
    sources = sorted((src / "java").rglob("*.java")) + sorted((BUILD / "generated").rglob("*.java"))
    run("javac", "-encoding", "UTF-8", "-source", "17", "-target", "17", "-classpath", PLATFORM, "-d", BUILD / "classes", *sources)
    run("jar", "cf", BUILD / "classes.jar", "-C", BUILD / "classes", ".")
    run(TOOLS / "d8", "--lib", PLATFORM, "--min-api", "26", "--output", BUILD / "dex", BUILD / "classes.jar")
    shutil.copyfile(BUILD / "resources.apk", BUILD / "unsigned.apk")
    with zipfile.ZipFile(BUILD / "unsigned.apk", "a", compression=zipfile.ZIP_DEFLATED) as apk:
        apk.write(BUILD / "dex/classes.dex", "classes.dex")
        apk.write(CORE, "lib/arm64-v8a/libmagpie.so")
        apk.write(BUN, "lib/arm64-v8a/libbun.so")
        for asset in sorted((src / "assets").rglob("*")):
            if asset.is_file(): apk.write(asset, "assets/" + str(asset.relative_to(src / "assets")))
    run(TOOLS / "zipalign", "-P", "16", "-f", "4", BUILD / "unsigned.apk", BUILD / "aligned.apk")
    KEY.parent.mkdir(parents=True, exist_ok=True)
    if not KEY.exists():
        ENV["MAGPIE_BUILD_KEY_PASSWORD"] = KEY_PASSWORD
        run("keytool", "-genkeypair", "-keystore", KEY, "-storetype", "PKCS12", "-storepass:env", "MAGPIE_BUILD_KEY_PASSWORD", "-keypass:env", "MAGPIE_BUILD_KEY_PASSWORD", "-alias", KEY_ALIAS, "-keyalg", "RSA", "-keysize", "3072", "-validity", "10000", "-dname", "CN=Magpie Mobile Community Preview")
        KEY.chmod(0o600)
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    ENV["MAGPIE_BUILD_KEY_PASSWORD"] = KEY_PASSWORD
    run(TOOLS / "apksigner", "sign", "--ks", KEY, "--ks-key-alias", KEY_ALIAS, "--ks-pass", "env:MAGPIE_BUILD_KEY_PASSWORD", "--out", OUTPUT, BUILD / "aligned.apk")
    badging = subprocess.check_output([str(TOOLS / "aapt2"), "dump", "badging", str(OUTPUT)], env=ENV, text=True)
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", badging, re.MULTILINE)
    if not package or package.groups() != (APPLICATION_ID, str(VERSION_CODE), VERSION_NAME):
        raise SystemExit("Packaged Android identity/version differs from the release metadata")
    run(TOOLS / "apksigner", "verify", "--verbose", OUTPUT)
    run(TOOLS / "zipalign", "-c", "-P", "16", "4", OUTPUT)
    print(OUTPUT)
    print("SHA-256:", hashlib.sha256(OUTPUT.read_bytes()).hexdigest())

if __name__ == "__main__": main()
