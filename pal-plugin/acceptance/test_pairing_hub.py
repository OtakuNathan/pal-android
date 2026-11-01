import asyncio
import json
from pathlib import Path
from types import SimpleNamespace
from uuid import uuid4

import pytest
from websockets.legacy.client import connect
from websockets.exceptions import InvalidStatusCode

from pal.channel.contracts import EndpointConfig
from pal.shared import RuntimeStatus
from android_companion.endpoint import CompanionEndpoint
from android_companion.hub import CompanionHub
from android_companion.pairing import TailnetPeer


def test_two_phone_pairing_routes_channels_and_survives_reload(tmp_path):
    async def run():
        class Repository:
            rows = {}
            def get(self, key):
                return self.rows.get(key)
            def upsert(self, *, endpoint_id, **values):
                self.rows[endpoint_id] = SimpleNamespace(**values, detached_at=None)

        class Manager:
            repository = Repository()
            def attach_endpoint(self, identifier):
                row = self.repository.get(identifier)
                endpoint = CompanionEndpoint(
                    endpoint=EndpointConfig(identifier, row.channel_kind, row.binding_key), data_root=tmp_path / identifier,
                    binding_metadata=row.binding_metadata, hub=hub,
                )
                asyncio.run_coroutine_threadsafe(endpoint.start_async(), loop).result(5)
                return SimpleNamespace(status=RuntimeStatus.OK)

        async def peer(address):
            assert address == "127.0.0.1"
            return TailnetPeer("tailnet-node", "personal.tail123.ts.net")

        loop = asyncio.get_running_loop()
        hub = CompanionHub(tmp_path, Manager(), bind_host="127.0.0.1", bind_port=0, resolve_peer=peer)
        original = CompanionEndpoint(endpoint=EndpointConfig("android_pal", "android_companion", "phone:pal"), data_root=tmp_path / "original", hub=hub)
        await original.start_async()
        assert original.inspect_health()["healthy"]
        port = hub.server.sockets[0].getsockname()[1]
        origin = f"ws://127.0.0.1:{port}"
        try:
            paired = []
            for name in ("first", "second"):
                device = str(uuid4())
                code = hub.gate.open()
                async with connect(origin + "/v1/pair") as ws:
                    await ws.send(json.dumps({"v": 1, "type": "pair", "device_id": device, "name": name, "code": code, "rpc_token": "a" * 64}))
                    receipt = json.loads(await ws.recv())
                    assert receipt["type"] == "paired"
                    assert receipt["phone_host"] == "personal.tail123.ts.net"
                    assert hub.registry.all()[device].rpc_token == "a" * 64
                    paired.append(receipt)
                # The successful code cannot provision another device.
                async with connect(origin + "/v1/pair") as ws:
                    await ws.send(json.dumps({"v": 1, "type": "pair", "device_id": str(uuid4()), "name": "extra", "code": code, "rpc_token": "b" * 64}))
                    assert json.loads(await ws.recv())["type"] == "pair_error"
            first, second = paired
            assert len(hub.registry.all()) == 2
            assert "/v1/channel" in hub.endpoints  # Original dedicated phone remains bound.
            with pytest.raises(InvalidStatusCode):
                async with connect(origin + first["channel_path"], extra_headers={"Authorization": "Bearer " + second["channel_token"]}):
                    pass
            async with connect(origin + first["channel_path"], extra_headers={"Authorization": "Bearer " + first["channel_token"]}) as ws:
                await ws.send(json.dumps({"v": 1, "type": "hello", "device_id": first["device_id"]}))
                assert json.loads(await ws.recv())["type"] == "history"
                await ws.send(json.dumps({"v": 1, "type": "input", "input_id": str(uuid4()), "text": "private first phone input", "source": "text"}))
                assert json.loads(await ws.recv())["type"] == "queued"
                assert len(hub.endpoints[first["channel_path"]].mailbox.peek_all()) == 1
                assert not hub.endpoints[second["channel_path"]].mailbox.peek_all()
                assert not original.mailbox.peek_all()
            # Reject browser-origin requests before any pairing code is consumed.
            with pytest.raises(InvalidStatusCode):
                async with connect(origin + "/v1/pair", origin="http://web.example"):
                    pass
            old = hub.endpoints[first["channel_path"]]
            await old.stop_async()
            assert not old.inspect_health()["healthy"]
            assert original.inspect_health()["healthy"]
            assert hub.server is not None  # Other phone channels retain their listener.
            replacement = CompanionEndpoint(endpoint=old.endpoint, data_root=old.data_root, binding_metadata=old.binding_metadata, hub=hub)
            await replacement.start_async()
            assert replacement._token == first["channel_token"]
            assert replacement._device == first["device_id"]
        finally:
            for endpoint in list(hub.endpoints.values()):
                await endpoint.stop_async()
            assert hub.server is None
    asyncio.run(run())
