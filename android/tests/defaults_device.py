#!/usr/bin/env python3
"""Run Android framework file-policy checks without networking or the core."""
import argparse
from pathlib import Path
import runpy
import subprocess
import tempfile
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("--serial", required=True)
parser.add_argument("--adb", default="adb")
args = parser.parse_args()
if not args.serial.startswith("emulator-"):
    raise SystemExit("This fixture package is restricted to Android emulators")
ROOT = Path(__file__).resolve().parents[1]
build = runpy.run_path(str(ROOT / "build.py"))
run, tools, platform = build["run"], build["TOOLS"], build["PLATFORM"]
adb = [args.adb, "-s", args.serial]
package = "ai.magpie.android.policytest"
(ROOT / "build").mkdir(exist_ok=True)
try:
    with tempfile.TemporaryDirectory(prefix="defaults-", dir=ROOT / "build") as folder:
        folder = Path(folder)
        manifest = folder / "AndroidManifest.xml"
        manifest.write_text(f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}" android:versionCode="1" android:versionName="test"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/><application android:label="Magpie Policy Test" android:debuggable="true" android:allowBackup="false"/><instrumentation android:name="ai.magpie.android.DefaultsTest" android:targetPackage="{package}"/></manifest>')
        classes, dex = folder / "classes", folder / "dex"
        classes.mkdir(); dex.mkdir()
        run(tools / "aapt2", "link", "-I", platform, "--manifest", manifest, "-o", folder / "unsigned.apk")
        run("javac", "-encoding", "UTF-8", "-source", "17", "-target", "17", "-classpath", platform, "-d", classes, ROOT / "app/src/main/java/ai/magpie/android/AndroidDefaults.java", ROOT / "tests/DefaultsTest.java")
        run("jar", "cf", folder / "classes.jar", "-C", classes, ".")
        run(tools / "d8", "--lib", platform, "--min-api", "26", "--output", dex, folder / "classes.jar")
        with zipfile.ZipFile(folder / "unsigned.apk", "a", zipfile.ZIP_DEFLATED) as apk: apk.write(dex / "classes.dex", "classes.dex")
        run(tools / "zipalign", "-f", "4", folder / "unsigned.apk", folder / "aligned.apk")
        run("keytool", "-genkeypair", "-keystore", folder / "test.p12", "-storepass", "test-only-password", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=Isolated Android Policy Test")
        run(tools / "apksigner", "sign", "--ks", folder / "test.p12", "--ks-pass", "pass:test-only-password", "--out", folder / "test.apk", folder / "aligned.apk")
        subprocess.run(adb + ["uninstall", package], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run(adb + ["install", "--no-incremental", str(folder / "test.apk")], check=True, stdout=subprocess.DEVNULL)
        result = subprocess.check_output(adb + ["shell", "am", "instrument", "-w", package + "/ai.magpie.android.DefaultsTest"], text=True)
        print(result)
        if "PASS:" not in result or "FAIL:" in result: raise SystemExit("Android settings policy regression failed")
finally:
    subprocess.run(adb + ["uninstall", package], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
