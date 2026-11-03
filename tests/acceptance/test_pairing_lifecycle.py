"""Use real Pal owners: pairing must publish an endpoint, not only its row."""
import asyncio
import json
import shutil
from pathlib import Path
from uuid import uuid4

from websockets.legacy.client import connect

from pal.core import PalCore
from pal.execution import register_with_core as register_execution
from pal.channel import ChannelRuntime, register_with_core as register_channel
from pal.control import ControlPlane, register_with_core as register_control
from pal.plugins import PluginHost
from pal.wizard import WizardService


def test_real_plugin_owner_publishes_paired_channel_and_reloads(tmp_path):
    wizard = WizardService()
    registration = wizard.provision_runtime(display_name="Phone pairing test", runtime_root=tmp_path,
                                           db_filename="test.sqlite3", pal_entrypoint="pal.runtime.test")
    db = wizard.create_database(registration)
    source = Path(__file__).resolve().parents[2] / "pal_plugin/android_companion"
    target = tmp_path / "plugins/community/android_companion"
    shutil.copytree(source / "android_companion", target / "android_companion", ignore=shutil.ignore_patterns("__pycache__"))
    shutil.copy2(source / "plugin.toml", target / "plugin.toml")
    core = PalCore()
    register_execution(core.context)
    register_control(core.context, ControlPlane())
    runtime = ChannelRuntime()
    register_channel(core.context, runtime, runtime_root=tmp_path)
    manager = core.context.require_port("channel:provider_manager")
    manager.repository.upsert(endpoint_id="android_pal", channel_kind="android_companion", binding_key="phone:pal", enabled=True,
                              binding_metadata={"bind_host": "127.0.0.1", "bind_port": 0})
    host = PluginHost(core.context, tmp_path)
    host.bootstrap()
    assert host._record("android_companion").attached, host._record("android_companion").last_error

    async def run():
        await runtime.start_async()
        original = runtime.get_endpoint("android_pal")
        hub = original.hub
        async def peer(address):
            # A copied plugin generation owns its own Python types.
            module = __import__(hub.__class__.__module__.rsplit(".", 1)[0] + ".pairing", fromlist=["TailnetPeer"])
            return module.TailnetPeer("node-fixture", "personal.tail123.ts.net")
        hub.resolve_peer = peer
        port = hub.server.sockets[0].getsockname()[1]
        device = str(uuid4())
        code = hub.gate.open()
        async with connect(f"ws://127.0.0.1:{port}/v1/pair") as ws:
            await ws.send(json.dumps({"v": 1, "type": "pair", "device_id": device, "name": "Personal phone", "code": code, "rpc_token": "c" * 64}))
            receipt = json.loads(await ws.recv())
        assert receipt["type"] == "paired", receipt
        identifier = "android_" + device.replace("-", "")
        assert manager.repository.get(identifier).binding_key == "phone:" + device
        assert runtime.get_endpoint(identifier).attached
        assert runtime.get_endpoint_hub(identifier).published
        retained_hub = runtime.get_endpoint_hub(identifier)
        result = await asyncio.to_thread(host.reattach, "android_companion")
        assert result["status"] == "ok", result
        assert runtime.get_endpoint_hub(identifier) is retained_hub
        replacement = runtime.get_endpoint(identifier)
        assert replacement._device == device and replacement._token == receipt["channel_token"]
        assert replacement.hub.registry.all()[device].dns_name == "personal.tail123.ts.net"
        await runtime.stop_async()
    try:
        asyncio.run(run())
    finally:
        host.shutdown()
        core.context.execution_runtime.shutdown()
        db.close()
