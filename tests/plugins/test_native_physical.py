import asyncio
from importlib.util import find_spec
import json
from types import SimpleNamespace
from uuid import uuid4

import pytest
from websockets.legacy.client import connect
from websockets.exceptions import InvalidStatusCode

if find_spec("pal.channel.native_endpoint_adapter") is None and find_spec("pal.core.runtime") is not None:
    pytest.skip("Physical channel tests require the native host. The pinned Python host uses PalCore.",
                allow_module_level=True)

from android_companion import native_physical as native


def test_companion_on_resident(tmp_path, monkeypatch):
    binding = native.PhysicalBinding(tmp_path, "phone", "android_companion", "android_companion",
                                     "0.4.0", "physical-1", (("status", "Status"),))
    record = SimpleNamespace(endpoint_id="phone", channel_kind=binding.kind, binding_key="phone",
                             send_policy_blob={}, binding_metadata={"bind_port": 0})
    monkeypatch.setattr(native, "read_physical_endpoint", lambda b: record)
    root = tmp_path / "data/channel/phone"
    root.mkdir(parents=True)
    device = str(uuid4())
    (root / "device").write_text(device)
    (root / "token").write_text("x" * 40)
    received = []

    def offer(envelope, actor, body):
        received.append((envelope.response_handle, actor, body))
        return body != "refuse"

    async def run():
        provider = native.CompanionPhysical(binding, offer)
        await provider.start()
        phone = provider.bridge
        url = f"ws://127.0.0.1:{phone.port}/v1/channel"
        headers = {"Authorization": "Bearer " + "x" * 40}
        hello = json.dumps(dict(v=1, type="hello", device_id=device, features=["radio.v1"]))

        async def read(ws, kind):
            packet = json.loads(await asyncio.wait_for(ws.recv(), 2))
            assert packet["type"] == kind
            if "delivery_id" in packet:
                await ws.send(json.dumps(dict(v=1, type="ack", delivery_id=packet["delivery_id"])))
            return packet

        try:
            with pytest.raises(InvalidStatusCode) as denied:
                async with connect(url):
                    pytest.fail("missing bearer accepted")
            assert denied.value.status_code == 401
            async with connect(url, extra_headers=headers) as ws:
                await ws.send(hello)
                await read(ws, "history")
                await ws.send(json.dumps(dict(v=1, type="input", input_id=str(uuid4()), source="voice", text="你好")))
                queued = await read(ws, "queued")
                handle, actor, text = received[0]
                assert (actor, text) == (f"phone:{device}", "你好")
                event = dict(endpoint_id="phone", reply_target=handle.reply_target, turn_id="t")
                phone.on_core_event("turn.start", event)
                assert (await read(ws, "turn_started"))["request_id"] == queued["request_id"]
                await read(ws, "admitted")
                await provider.render(handle, (("text", "tool"), ("message_end",), ("text", "你")), "preview")
                phone.on_core_event("turn.end", event)
                await provider.render(handle, (("text", "好"), ("complete", "generation", "stop")), "terminal")
                reply = json.loads(await ws.recv())
                assert reply["text"] == "你好" and reply["status"] == "success"
            await asyncio.sleep(0.05)
            async with connect(url, extra_headers=headers) as ws:
                await ws.send(hello)
                await read(ws, "history")
                assert await read(ws, "reply") == reply
                await ws.send(json.dumps(dict(v=1, type="input", input_id=str(uuid4()), source="voice", text="refuse")))
                assert (await read(ws, "reply"))["status"] == "failed"
                assert phone.inspect_health()["healthy"]
        finally:
            await provider.stop()

    asyncio.run(asyncio.wait_for(run(), 8))


def test_pair_through_sidecar_and_reconnect(tmp_path, monkeypatch):
    import os
    import re
    import sqlite3

    from pal.foundation.sidecar import SidecarEndpoint, SidecarRpcClient

    # The real transport and RPC are exercised without consulting the user's tailnet.
    cli = tmp_path / "tailscale"
    cli.write_text("""#!/bin/sh
if [ "$1" = "status" ]; then
 echo '{"BackendState":"Running","CurrentTailnet":{"MagicDNSEnabled":true},"Self":{"DNSName":"pal.example.ts.net."}}'
else
 echo '{"Node":{"Name":"phone.example.ts.net.","StableID":"node1"}}'
fi
""")
    cli.chmod(0o700)
    monkeypatch.setenv("PATH", f"{tmp_path}:{os.environ['PATH']}")
    binding = native.PhysicalBinding(tmp_path, "phone", "android_companion", "android_companion",
                                     "0.4.0", "physical-1")
    record = SimpleNamespace(endpoint_id="phone", channel_kind=binding.kind, binding_key="phone",
                             send_policy_blob={}, binding_metadata={"bind_port": 0})
    monkeypatch.setattr(native, "read_physical_endpoint", lambda b: record)
    root = tmp_path / "data/channel/phone"
    root.mkdir(parents=True)
    (root / "device").write_text(str(uuid4()))
    (root / "token").write_text("a" * 40)
    disabled = uuid4()
    with sqlite3.connect(tmp_path / "pal.sqlite3") as db:
        db.execute("CREATE TABLE channel_endpoints(endpoint_id, binding_key)")
        db.execute("INSERT INTO channel_endpoints VALUES (?,?)", ("android_" + disabled.hex, "disabled"))

    async def run():
        client = SidecarRpcClient(SidecarEndpoint(tmp_path, "android_companion"), unix_only=True)
        device = str(uuid4())
        received = []

        async def code():
            message = (await client.request("open_pairing"))["message"]
            return re.search(r"配对码：(\d{8})", message)[1]

        async def pair(identity, digits):
            async with connect(url + "/v1/pair") as ws:
                await ws.send(json.dumps(dict(v=1, type="pair", device_id=identity,
                                              name="Test", code=digits, rpc_token="f"*64)))
                return json.loads(await ws.recv())

        for generation in range(2):
            provider = native.CompanionPhysical(binding, lambda e, a, b: received.append((e, a, b)) is None)
            await provider.start()
            try:
                url = f"ws://127.0.0.1:{provider.bridge.port}"
                if generation == 0:
                    assert (await pair(str(disabled), await code()))["type"] == "pair_error"
                    digits = await code()
                    receipt = await pair(device, digits)
                    assert receipt["type"] == "paired"
                    assert (await pair(device, digits))["type"] == "pair_error"
                headers = {"Authorization": "Bearer " + receipt["channel_token"]}
                with pytest.raises(InvalidStatusCode):
                    async with connect(url + "/v1/channel", extra_headers=headers):
                        pytest.fail("other phone bearer accepted")
                async with connect(url + receipt["channel_path"], extra_headers=headers) as ws:
                    await ws.send(json.dumps(dict(v=1, type="hello", device_id=device)))
                    assert json.loads(await ws.recv())["type"] == "history"
                    if generation == 0:
                        await ws.send(json.dumps(dict(v=1, type="input", input_id=str(uuid4()), source="text", text="/status")))
                        assert json.loads(await ws.recv())["type"] == "queued"
                        envelope, actor, body = received[0]
                        assert (actor, body) == (f"phone:{device}", "/status")
                        await provider.render(envelope.response_handle, (("text","online"), ("complete","control","stop")), "terminal")
                        assert json.loads(await ws.recv())["text"] == "online"
            finally:
                await provider.stop()
    asyncio.run(asyncio.wait_for(run(), 15))
