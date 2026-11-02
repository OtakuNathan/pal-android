#!/usr/bin/env python3
"""Exercise actual background, lock, SIGKILL and boot recovery without a person."""
import argparse
import asyncio
import json
import os
from pathlib import Path
import re
import subprocess
import time
from urllib.request import Request, urlopen

from websockets.legacy.server import serve
from websockets.exceptions import ConnectionClosed

PACKAGE = "dev.pal.android"
TOKEN = "disposable-emulator-fixture-not-a-user-credential"


async def adb(*arguments, timeout=30):
    result = await asyncio.to_thread(subprocess.run, ["adb", *arguments], capture_output=True, text=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f"adb {arguments[0]} failed: {result.stderr[-2000:]}")
    return result.stdout.strip()


async def until(description, predicate, timeout=40):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            result = await predicate()
            if result:
                return result
        except (OSError, ValueError, RuntimeError):
            pass
        await asyncio.sleep(.5)
    raise AssertionError(description)


class Host:
    def __init__(self):
        self.device = None
        self.connections = 0
        self.active = set()
        self.inputs = 0

    async def connection(self, socket, path):
        assert path == "/v1/channel"
        assert socket.request_headers["Authorization"] == "Bearer " + TOKEN
        hello = json.loads(await socket.recv())
        assert hello["type"] == "hello"
        if self.device is not None:
            assert hello["device_id"] == self.device
        self.device = hello["device_id"];self.connections += 1;self.active.add(socket)
        try:
            await socket.send(json.dumps({"v": 1, "type": "history", "messages": []}))
            async for raw in socket:
                if json.loads(raw)["type"] == "input":
                    self.inputs += 1
        except ConnectionClosed:
            pass
        finally:
            self.active.discard(socket)


async def run(soak_seconds, report):
    assert await adb("shell", "getprop", "ro.kernel.qemu") == "1", "Refusing to seed or reboot a real phone"
    # Android 11/13 SELinux forbids runas_app -> untrusted_app SIGKILL even
    # for the same uid. Disposable AOSP CI images support a root shell.
    for _ in range(3):
        try:
            await adb("root")
        except RuntimeError:
            # Older images close the transport before acknowledging adbd's restart.
            # The shell uid below, not this acknowledgement, is proof.
            pass
        await adb("wait-for-device")
        if await adb("shell", "id", "-u") == "0":
            break
    else:
        raise AssertionError("Process-death acceptance requires a disposable rootable emulator")
    host = Host()
    server = await serve(host.connection, "127.0.0.1", 0)
    port = server.sockets[0].getsockname()[1]
    local_port = None
    stages = {}
    started = time.monotonic()

    async def forward():
        nonlocal local_port
        await adb("reverse", f"tcp:{port}", f"tcp:{port}")
        local_port = int(await adb("forward", "tcp:0", "tcp:8780"))

    async def descriptor():
        def read():
            with urlopen(Request(f"http://127.0.0.1:{local_port}/v1/device", headers={"Authorization": "Bearer " + TOKEN}), timeout=3) as response:
                return json.load(response)
        return await asyncio.to_thread(read)

    async def connected():
        return bool(host.active) and await descriptor()

    async def wake_lock():
        text = await adb("shell", "dumpsys", "power")
        return bool(re.search(r"(?m)^\s*PARTIAL_WAKE_LOCK\s+[\"\']Pal:voice-input[\"\']", text))

    async def open_app():
        await adb("shell", "input", "keyevent", "224")
        await adb("shell", "wm", "dismiss-keyguard")
        await adb("shell", "am", "start", "-n", f"{PACKAGE}/.MainActivity", "--ez", "open_settings", "true")

    try:
        await forward()
        # Match the dedicated phone's explicit background-running setup. API 30
        # otherwise cancels sticky restart records when the idle uid is recreated.
        await adb("shell", "cmd", "deviceidle", "whitelist", "+" + PACKAGE)
        allowlist = await adb("shell", "cmd", "deviceidle", "whitelist")
        assert re.search(r"(?m)^user," + re.escape(PACKAGE) + r",", allowlist)
        stages["battery_exemption"] = "configured"
        seed = await adb("shell", "am", "instrument", "-w", "-e", "class", f"{PACKAGE}.UnattendedRecoveryTest#seed",
                         "-e", "recovery_port", str(port), f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner", timeout=90)
        assert "OK (1 test)" in seed, seed
        await open_app()
        initial = await until("initial channel or RPC unavailable", connected)
        await until("active microphone does not hold its scoped wake lock", wake_lock)
        await adb("shell", "input", "keyevent", "3")
        end = time.monotonic() + soak_seconds
        while time.monotonic() < end:
            assert (await descriptor())["id"] == initial["id"] and host.active
            await asyncio.sleep(min(2, max(.01, end-time.monotonic())))
        stages["background_seconds"] = soak_seconds
        await adb("shell", "input", "keyevent", "223")
        await asyncio.sleep(8)
        assert (await descriptor())["id"] == initial["id"] and host.active
        assert await wake_lock(), "screen-off recording lost its wake lock"
        stages["screen_off"] = "passed"
        await adb("shell", "input", "keyevent", "224")
        await adb("shell", "wm", "dismiss-keyguard")
        await adb("shell", "input", "keyevent", "3")
        old_pid = await adb("shell", "pidof", PACKAGE)
        assert re.fullmatch(r"[0-9]+", old_pid), "Expected one app process"
        await adb("shell", "kill", "-9", old_pid)
        async def restarted():
            info = await connected()
            return info if info and info["session"] != initial["session"] else False
        restored = await until("sticky host did not reconnect after SIGKILL", restarted, timeout=60)
        assert restored["id"] == initial["id"] and restored["session"] != initial["session"]
        await open_app()
        await until("visible app did not restore wanted voice after process death", wake_lock)
        stages["process_death"] = "passed"
        # Boot recovery starts from the background. Waiting for Home also lets
        # the avatar pause before the emulator tears down its ANGLE context.
        await adb("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME")
        previous_boot = await adb("shell", "cat", "/proc/sys/kernel/random/boot_id")
        if initial["sdk"] == 30:
            # The API 30 emulator's ANGLE host context can deadlock on a guest
            # warm reboot. Cold-start the same persisted AVD without snapshots;
            # this still requires a fresh kernel and its real boot receiver.
            avd = (await adb("emu", "avd", "name")).splitlines()[0].strip()
            serial = await adb("get-serialno")
            assert re.fullmatch(r"[A-Za-z0-9_.-]+", avd)
            assert re.fullmatch(r"emulator-[0-9]+", serial)
            binary = Path(os.environ["ANDROID_HOME"]) / "emulator" / "emulator"
            await adb("emu", "kill")
            await asyncio.sleep(3)
            with (report.parent / "recovery-emulator.log").open("wb") as log:
                subprocess.Popen([str(binary), "-avd", avd, "-port", serial.split("-")[1],
                    "-no-window", "-gpu", "swangle", "-no-snapshot", "-noaudio", "-no-boot-anim"],
                    stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
        else:
            try:
                await adb("reboot", timeout=60)
            except (subprocess.TimeoutExpired, RuntimeError):
                # A closed transport is not proof either way; verify a new kernel
                # boot identity and fresh app incarnation before accepting recovery.
                pass
        await adb("wait-for-device", timeout=180)

        async def booted():
            return (await adb("shell", "getprop", "sys.boot_completed") == "1"
                    and await adb("shell", "cat", "/proc/sys/kernel/random/boot_id") != previous_boot)
        await until("emulator did not boot", booted, timeout=150)
        await forward()
        rebooted = await until("boot receiver did not restore channel and RPC", connected, timeout=60)
        assert rebooted["id"] == initial["id"] and rebooted["session"] != restored["session"]
        assert not await wake_lock(), "boot must not silently start a microphone foreground service"
        stages["boot_host_restore"] = "passed"
        await open_app()
        await until("opening app did not restore wanted voice after reboot", wake_lock)
        stages["voice_resume_after_open"] = "passed"
        verification = await adb("shell", "am", "instrument", "-w", "-e", "class",
            f"{PACKAGE}.UnattendedRecoveryTest#verifyIdentityAfterReboot", f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner", timeout=60)
        assert "OK (1 test)" in verification, verification
        assert host.inputs == 0, "background or reconnect replayed an input"
        stages["identity_and_preferences"] = "passed"
        stages["automatic_input_replays"] = host.inputs
        stages["channel_connections"] = host.connections
        stages["status"] = "passed"
    finally:
        stages.setdefault("status", "failed")
        stages["elapsed_seconds"] = round(time.monotonic()-started, 2)
        report.parent.mkdir(parents=True, exist_ok=True);report.write_text(json.dumps(stages, indent=2)+"\n")
        server.close();await server.wait_closed()
        try:
            if local_port is not None:
                await adb("forward", "--remove", f"tcp:{local_port}")
            await adb("reverse", "--remove", f"tcp:{port}")
        except RuntimeError:
            pass
    print(json.dumps(stages))


if __name__ == "__main__":
    parser = argparse.ArgumentParser();parser.add_argument("--soak-seconds", type=int, default=60)
    parser.add_argument("--report", type=Path, default=Path("app/build/recovery-results.json"))
    arguments = parser.parse_args()
    asyncio.run(run(arguments.soak_seconds, arguments.report))
