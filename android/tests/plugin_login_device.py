#!/usr/bin/env python3
"""Check plugin sign-in gates on an emulator with ElevenLabs 0.1.2 installed.

Uses an empty key: never submits credentials or completes a vendor login.
adb root is needed only to read the emulator's private Web key. The service
and plugin host remain ordinary app processes. No external network is used.
"""
import argparse
import http.cookiejar
import json
import subprocess
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--serial", required=True)
parser.add_argument("--adb", default="adb")
parser.add_argument("--package", choices=["ai.magpie.android", "ai.magpie.android.lab"], default="ai.magpie.android.lab")
args = parser.parse_args()
if not args.serial.startswith("emulator-"):
    raise SystemExit("Only Android emulators are allowed")
adb = [args.adb, "-s", args.serial]
package = args.package


def run(*command):
    return subprocess.check_output(adb + list(command), text=True).strip()


port = run("forward", "tcp:0", "tcp:3430")
origin = "http://127.0.0.1:" + port
client = None
original_off = None


def connect():
    global client
    prefs = ET.fromstring(run("exec-out", "cat", f"/data/user/0/{package}/shared_prefs/private.xml"))
    key = next(node.text for node in prefs if node.get("name") == "web_key")
    client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    for attempt in range(60):
        try:
            client.open(origin + "/?k=" + key, timeout=2).read()
            return
        except (OSError, urllib.error.URLError):
            time.sleep(.5)
    raise AssertionError("Emulator Web API did not become ready")


def api(path, body=None):
    req = urllib.request.Request(origin + "/api/" + path,
        data=json.dumps(body).encode() if body is not None else None,
        headers={"Content-Type": "application/json", "Origin": origin})
    try:
        with client.open(req, timeout=30) as response:
            return response.status, json.load(response)
    except urllib.error.HTTPError as error:
        return error.code, json.load(error)


def restart():
    run("shell", "am", "force-stop", package)
    run("shell", "am", "start", "-n", package + "/ai.magpie.android.MainActivity")
    connect()


def sign_in_error():
    code, data = api("plugin-signin", {"provider": "elevenlabs", "method": 0, "key": ""})
    assert code == 400, code
    return data["error"]


try:
    connect()
    _, settings = api("settings")
    assert not settings.get("noAccountsEnv"), "Host forces MAGPIE_NO_ACCOUNTS; plugin login blocked"
    _, providers = api("providers")
    fixture = next(p for p in providers["plugins"] if p["id"] == "elevenlabs")
    assert fixture["methods"][0]["type"] == "api", "Install the ElevenLabs 0.1.2 fixture first"
    original_off = bool(settings.get("noAccountDiscovery"))
    for off in (False, True):
        code, state = api("settings/account-discovery", {"off": off})
        assert code == 200 and bool(state.get("noAccountDiscovery")) == off
        expected = "subscription accounts are off" if off else "enter the key"
        assert expected in sign_in_error()
        restart()
        assert expected in sign_in_error(), "Saved privacy choice changed after restart"
        print("PASS: subscription accounts", "off blocks login" if off else "on reaches key validation",
              "before and after service restart")
finally:
    try:
        if original_off is not None:
            api("settings/account-discovery", {"off": original_off})
    finally:
        run("forward", "--remove", "tcp:" + port)
