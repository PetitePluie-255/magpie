#!/usr/bin/env python3
"""Build a signed APK using Android SDK tools, with no Maven/Gradle download."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parent
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
TOOLS = SDK / "build-tools/36.0.0"
PLATFORM = SDK / "platforms/android-37.0/android.jar"
CORE_SHA = "db1e5d70fe20e5fcb1cc996ce516f8d63334bbf6e0ef5bc69ed60019d40f4102"
CORE = ROOT / "app/src/main/jniLibs/arm64-v8a/libmagpie.so"
BUILD = ROOT / "build"
OUTPUT = Path(os.environ.get("APK_OUTPUT", str(ROOT / "dist/Magpie-Mobile-0.1.0-arm64.apk")))
KEY = Path(os.environ.get("APK_KEYSTORE", str(ROOT.parent / "magpie-signing/mobile.p12")))
ENV = dict(os.environ)
if not ENV.get("JAVA_HOME"):
    ENV["JAVA_HOME"] = subprocess.check_output(["/usr/libexec/java_home", "-v", "17"], text=True).strip()
ENV["PATH"] = ENV["JAVA_HOME"] + "/bin:" + ENV.get("PATH", "")

def run(*args):
    subprocess.run([str(a) for a in args], cwd=ROOT, env=ENV, check=True)

def main():
    if hashlib.sha256(CORE.read_bytes()).hexdigest() != CORE_SHA:
        raise SystemExit("Core SHA-256 differs from upstream v0.1.5194 release.")
    if BUILD.exists():
        shutil.rmtree(BUILD)
    for part in ["compiled", "generated", "classes", "dex"]:
        (BUILD / part).mkdir(parents=True)
    src = ROOT / "app/src/main"
    run(TOOLS / "aapt2", "compile", "--dir", src / "res", "-o", BUILD / "compiled")
    run(TOOLS / "aapt2", "link", "-I", PLATFORM, "--manifest", src / "AndroidManifest.xml", "--java", BUILD / "generated", "-o", BUILD / "resources.apk", *sorted((BUILD / "compiled").glob("*.flat")))
    sources = sorted((src / "java").rglob("*.java")) + sorted((BUILD / "generated").rglob("*.java"))
    run("javac", "-encoding", "UTF-8", "-source", "17", "-target", "17", "-classpath", PLATFORM, "-d", BUILD / "classes", *sources)
    run("jar", "cf", BUILD / "classes.jar", "-C", BUILD / "classes", ".")
    run(TOOLS / "d8", "--lib", PLATFORM, "--min-api", "26", "--output", BUILD / "dex", BUILD / "classes.jar")
    shutil.copyfile(BUILD / "resources.apk", BUILD / "unsigned.apk")
    with zipfile.ZipFile(BUILD / "unsigned.apk", "a", compression=zipfile.ZIP_DEFLATED) as apk:
        apk.write(BUILD / "dex/classes.dex", "classes.dex")
        apk.write(CORE, "lib/arm64-v8a/libmagpie.so")
        for asset in sorted((src / "assets").rglob("*")):
            if asset.is_file(): apk.write(asset, "assets/" + str(asset.relative_to(src / "assets")))
    run(TOOLS / "zipalign", "-P", "16", "-f", "4", BUILD / "unsigned.apk", BUILD / "aligned.apk")
    KEY.parent.mkdir(parents=True, exist_ok=True)
    if not KEY.exists():
        run("keytool", "-genkeypair", "-keystore", KEY, "-storetype", "PKCS12", "-storepass", "magpie-local-preview", "-keypass", "magpie-local-preview", "-alias", "magpie-mobile", "-keyalg", "RSA", "-keysize", "3072", "-validity", "10000", "-dname", "CN=Magpie Mobile Community Preview")
        KEY.chmod(0o600)
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    run(TOOLS / "apksigner", "sign", "--ks", KEY, "--ks-key-alias", "magpie-mobile", "--ks-pass", "pass:magpie-local-preview", "--out", OUTPUT, BUILD / "aligned.apk")
    run(TOOLS / "apksigner", "verify", "--verbose", OUTPUT)
    run(TOOLS / "zipalign", "-c", "-P", "16", "4", OUTPUT)
    print(OUTPUT)
    print("SHA-256:", hashlib.sha256(OUTPUT.read_bytes()).hexdigest())

if __name__ == "__main__": main()
