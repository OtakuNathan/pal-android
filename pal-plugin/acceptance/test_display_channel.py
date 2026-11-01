import asyncio
import json
from uuid import uuid4

from websockets.legacy.client import connect

from pal.channel.contracts import EndpointConfig
from pal.shared import EventKind
from android_companion.endpoint import CompanionEndpoint


def test_display_frames_are_ephemeral_and_controls_complete_without_model_turn(tmp_path):
    async def run():
        endpoint = CompanionEndpoint(endpoint=EndpointConfig("phone", "android_companion", "fixture"),
                                     data_root=tmp_path, binding_metadata={"bind_host": "127.0.0.1", "bind_port": 0})
        await endpoint.start_async()
        endpoint.apply_control_catalog({"commands": [{"command": "android_pair", "description": "配对手机"}]})
        endpoint.on_runtime_state({"sleeping": True, "turns": []})
        await asyncio.sleep(0)
        try:
            port = endpoint._server.sockets[0].getsockname()[1]
            async with connect(f"ws://127.0.0.1:{port}/v1/channel", extra_headers={"Authorization": "Bearer " + (tmp_path / "token").read_text()}) as ws:
                await ws.send(json.dumps({"v": 1, "type": "hello", "device_id": str(uuid4()), "features": ["activity.v1", "commands.v1"]}))
                assert json.loads(await ws.recv())["type"] == "history"
                activity, commands = [json.loads(await ws.recv()) for _ in range(2)]
                assert activity["mode"] == "sleeping"
                assert commands["commands"][0]["command"] == "android_pair"
                client = str(uuid4())
                await ws.send(json.dumps({"v": 1, "type": "input", "input_id": client, "text": "/android_pair", "source": "text"}))
                queued = json.loads(await ws.recv())
                assert queued["type"] == "queued"
                assert endpoint.mailbox.peek_all()[0].event.event_kind == EventKind.SLASH_COMMAND
                handle = endpoint.build_response_handle(reply_target={"request_id": queued["request_id"]})
                endpoint.send_reply(handle, "一次性配对码：12345678")
                reply = json.loads(await ws.recv())
                assert reply["type"] == "reply" and reply["input_ids"] == [client]
                assert reply["text"].endswith("12345678")
                assert not endpoint._joins and not endpoint._requests
                # Activity and catalogs are never durable deliveries or chat text.
                assert all(value["type"] not in {"activity", "commands"} for value in endpoint._journal.pending.values())
                endpoint.on_runtime_state({"sleeping": False, "turns": []})
                assert json.loads(await ws.recv())["mode"] == "standby"
        finally:
            await endpoint.stop_async()
    asyncio.run(run())
