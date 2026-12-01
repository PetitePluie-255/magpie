#!/usr/bin/env python3
"""Exercise bootstrap policy in an isolated lab package, never a physical phone.

Build with APPLICATION_ID=ai.magpie.android.lab, then:
python3 android/tests/emulator_defaults.py --serial emulator-5554 --apk lab.apk
"""
import argparse
import json
from pathlib import Path
import subprocess
import time
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser()
parser.add_argument("--serial", required=True)
parser.add_argument("--apk", type=Path, required=True)
parser.add_argument("--adb", default="adb")
args = parser.parse_args()
if not args.serial.startswith("emulator-"):
    raise SystemExit("This destructive fixture check is restricted to Android emulators")
package = "ai.magpie.android.lab"
directory = f"/data/user/0/{package}/files/home/.config/magpie"
settings = directory + "/settings.json"
adb = [args.adb, "-s", args.serial]

def run(*command, data=None, check=True):
    return subprocess.run(adb + list(command), input=data, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=check).stdout

def stop(): run("shell", "am", "force-stop", package)
def start():
    run("shell", "am", "start", "-n", package + "/ai.magpie.android.MainActivity")
def read_settings(): return json.loads(run("exec-out", "cat", settings))
def wait_settings(predicate):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        try:
            actual = read_settings()
            if predicate(actual): return actual
        except (json.JSONDecodeError, subprocess.CalledProcessError): pass
        time.sleep(.4)
    raise AssertionError("Android bootstrap never reached the required settings")

def write_settings(content):
    uid = run("shell", "stat", "-c", "%u", f"/data/user/0/{package}").decode().strip()
    run("shell", "mkdir", "-p", directory)
    run("shell", "sh", "-c", "'cat > " + settings + "'", data=content)
    run("shell", "chown", "-R", uid + ":" + uid, f"/data/user/0/{package}/files")

try:
    run("root"); run("wait-for-device")
    # Stop the ordinary app only on this test emulator so its loopback ports
    # cannot be mistaken for those of the isolated test variant.
    run("shell", "am", "force-stop", "ai.magpie.android")
    run("shell", "svc", "wifi", "disable"); run("shell", "svc", "data", "disable")
    run("install", "-r", "--no-incremental", str(args.apk.resolve()))
    run("shell", "pm", "clear", package)
    run("shell", "pm", "grant", package, "android.permission.POST_NOTIFICATIONS", check=False)
    run("shell", "input", "keyevent", "224"); run("shell", "wm", "dismiss-keyguard")
    start()
    actual = wait_settings(lambda s: s.get("gatewayMode") == "off" and all(s.get(k) is True for k in ["noAutoUpdate", "noAutoDownload"]))
    assert not actual.get("noUpdatePill", False), "Page update entry remains disabled"
    print("PASS: fresh install keeps Agents and page update entry enabled; core self-updates disabled", flush=True)
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        try: run("shell", "uiautomator", "dump", "/sdcard/magpie-lab.xml")
        except subprocess.CalledProcessError:
            time.sleep(.5)
            continue
        texts = [n.get("text") or n.get("content-desc", "") for n in ET.fromstring(run("exec-out", "cat", "/sdcard/magpie-lab.xml")).iter("node")]
        if any(t in ["Agent", "Agents", "代理"] for t in texts):
            assert not any("Magpie Mobile ·" in t or "APK 更新" == t for t in texts), "Native update header still consumes page space"
            break
        time.sleep(.5)
    else: raise AssertionError("Agents page did not appear in the actual Android UI")
    print("PASS: actual Android UI exposes Agents without a native update header", flush=True)
    stop()
    write_settings(json.dumps({"gatewayMode": "on", "theme": "dark", "nativeFixture": {"keep": True}}).encode())
    start()
    actual = wait_settings(lambda s: s.get("noAutoUpdate") is True)
    assert actual["gatewayMode"] == "on" and actual["theme"] == "dark" and actual["nativeFixture"] == {"keep": True}, {k: actual.get(k) for k in ["gatewayMode", "theme", "nativeFixture"]}
    print("PASS: explicit gateway mode, theme and unknown user settings survive", flush=True)
    stop()
    write_settings(json.dumps({"gatewayMode": "on", "theme": "dark", "nativeFixture": {"recovered": True}}).encode())
    run("shell", "mv", settings, settings + ".bak")
    start()
    actual = wait_settings(lambda s: s.get("noAutoUpdate") is True)
    assert actual["gatewayMode"] == "on" and actual["nativeFixture"] == {"recovered": True}, "Interrupted AtomicFile backup was replaced with fresh defaults"
    print("PASS: interrupted settings backup is recovered before applying defaults", flush=True)
    stop()
    bad = b"{corrupted-settings"
    write_settings(bad)
    start()
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        log = run("exec-out", "cat", f"/data/user/0/{package}/files/core.log", check=False)
        if "启动失败".encode() in log: break
        time.sleep(.3)
    else: raise AssertionError("Invalid JSON did not refuse startup")
    assert run("exec-out", "cat", settings) == bad
    print("PASS: corrupt settings refuse startup without overwriting data", flush=True)
finally:
    stop()
    run("uninstall", package, check=False)
    run("shell", "svc", "wifi", "enable"); run("shell", "svc", "data", "enable")
