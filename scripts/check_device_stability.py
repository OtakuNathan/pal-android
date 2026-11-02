#!/usr/bin/env python3
"""Read-only RPC soak; optional explicit screen lock/reboot on an unsecured test phone.

Credentials stay in memory and come from adb run-as; no enrollment or model turn.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
from urllib.request import Request, ProxyHandler, build_opener
from xml.etree import ElementTree


def run(args):
    def adb(*items, timeout=30):
        return subprocess.check_output(["adb", "-s", args.serial, *items], timeout=timeout)

    def preferences():
        root = ElementTree.fromstring(adb("exec-out", "run-as", "dev.pal.android", "cat", "shared_prefs/pal.xml"))
        return {entry.get("name"): entry.text if entry.tag == "string" else entry.get("value") for entry in root}

    def identity():
        values = preferences()
        keys = ("device", "token", "channel.url", "channel.token", "voice.profile", "voice.input", "voice.output", "privilege.v2.paired")
        present = subprocess.run(["adb", "-s", args.serial, "shell", "run-as", "dev.pal.android", "test", "-f", "files/voice/speaker-profile.v1.json"], capture_output=True, timeout=10).returncode == 0
        profile = adb("exec-out", "run-as", "dev.pal.android", "cat", "files/voice/speaker-profile.v1.json") if present else b""
        return hashlib.sha256(json.dumps({key: values.get(key) for key in keys}, sort_keys=True).encode()).hexdigest(), hashlib.sha256(profile).hexdigest()

    baseline = identity()
    token = preferences()["token"]
    opener = build_opener(ProxyHandler({}))

    def read():
        with opener.open(Request(args.host.rstrip("/") + "/v1/device", headers={"Authorization": "Bearer " + token}), timeout=5) as response:
            return json.load(response)

    first = read()
    assert first["id"] == preferences()["device"], "RPC host is not the selected adb device"
    assert args.seconds > 0, "A positive soak duration is required"
    assert first["ready"]["accessibility"] and first["ready"]["workspace"], "Restore phone control before starting the soak"
    if args.lock or args.reboot:
        policy = adb("shell", "dumpsys", "window", "policy").decode()
        assert re.search(r"\bsecure=false\b", policy), "Screen lock/reboot requires an unsecured dedicated test phone"
    result = {"sdk": first["sdk"], "polls": 0, "max_rpc_seconds": 0, "requested_seconds": args.seconds}
    started = time.monotonic()
    try:
        if args.lock:
            adb("shell", "input", "keyevent", "3");adb("shell", "input", "keyevent", "223")
        deadline = time.monotonic() + args.seconds
        while time.monotonic() < deadline:
            before = time.monotonic();value = read()
            assert value["id"] == first["id"] and value["session"] == first["session"], "Phone identity or host incarnation changed during soak"
            assert value["ready"]["accessibility"] and value["ready"]["workspace"] and not value["ready"]["human_owned"], "Phone control lost readiness"
            result["polls"] += 1;result["max_rpc_seconds"] = max(result["max_rpc_seconds"], round(time.monotonic()-before, 3))
            time.sleep(min(5, max(.01, deadline-time.monotonic())))
        result["background_soak"] = "passed"
        if args.reboot:
            adb("reboot");adb("wait-for-device", timeout=180)
            limit = time.monotonic() + 180
            while time.monotonic() < limit:
                try:
                    value = read()
                    if value["id"] == first["id"] and value["session"] != first["session"] and value["ready"]["accessibility"] and value["ready"]["workspace"]:
                        break
                except (OSError, ValueError):
                    pass
                time.sleep(2)
            else:
                raise AssertionError("Phone did not restore control after boot")
            result["boot_restore"] = "passed"
        assert identity() == baseline, "Private voice or connection configuration changed"
        result["preferences_and_profile"] = "preserved";result["status"] = "passed"
    finally:
        result.setdefault("status", "failed");result["elapsed_seconds"] = round(time.monotonic()-started, 2)
        args.report.parent.mkdir(parents=True, exist_ok=True);args.report.write_text(json.dumps(result, indent=2)+"\n")
        if args.lock or args.reboot:
            adb("shell", "input", "keyevent", "224")
            adb("shell", "wm", "dismiss-keyguard")
            adb("shell", "am", "start", "-n", "dev.pal.android/.MainActivity")
    print(json.dumps(result))


if __name__ == "__main__":
    parser = argparse.ArgumentParser();parser.add_argument("--serial", required=True)
    parser.add_argument("--host", required=True);parser.add_argument("--seconds", type=int, default=1800)
    parser.add_argument("--lock", action="store_true");parser.add_argument("--reboot", action="store_true")
    parser.add_argument("--report", type=Path, required=True)
    run(parser.parse_args())
