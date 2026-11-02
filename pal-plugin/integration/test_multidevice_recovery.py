"""Real sockets, Pal endpoint queues and Core bus; no model or live runtime."""
import asyncio
from contextlib import asynccontextmanager
import json
from uuid import uuid4

import pytest
from websockets.legacy.client import connect
from websockets.exceptions import ConnectionClosed, InvalidStatusCode

from pal.channel.contracts import EndpointConfig, ChannelStreamUpdate, ResponseHandle
from pal.core.core_events import CoreEventBus
from pal.shared import ChannelStreamUpdateKind
from android_companion.endpoint import CompanionEndpoint
from android_companion.hub import CompanionHub


def endpoint(root, hub, number, device):
    return CompanionEndpoint(endpoint=EndpointConfig(f"phone_{number}", "android_companion", f"phone:{device}"),
        paired=True, data_root=root / f"phone_{number}", hub=hub,
        binding_metadata={"channel_path": f"/v1/channel/{device}", "device_id": device})


@asynccontextmanager
async def phones(root):
    hub = CompanionHub(root, None, bind_host="127.0.0.1", bind_port=0)
    devices = [str(uuid4()), str(uuid4())]
    endpoints = [endpoint(root, hub, i, device) for i, device in enumerate(devices)]
    for item in endpoints:
        await item.start_async()
    try:
        yield hub, endpoints, devices
    finally:
        for item in list(hub.endpoints.values()):
            await item.stop_async()


def url(hub, item):
    port = hub.server.sockets[0].getsockname()[1]
    return f"ws://127.0.0.1:{port}" + item.binding_metadata["channel_path"]


async def receive(socket, kind):
    seen = []
    async with asyncio.timeout(3):
        while True:
            value = json.loads(await socket.recv());seen.append(value["type"])
            if "delivery_id" in value:
                await socket.send(json.dumps({"v": 1, "type": "ack", "delivery_id": value["delivery_id"]}))
            if value["type"] == kind:
                return value, seen


async def hello(socket, device):
    await socket.send(json.dumps({"v": 1, "type": "hello", "device_id": device, "features": ["radio.v1"]}))
    return (await receive(socket, "history"))[0]


async def send(socket, text, input_id=None):
    input_id = input_id or str(uuid4())
    await socket.send(json.dumps({"v": 1, "type": "input", "input_id": input_id, "text": text, "source": "voice"}))
    return input_id, (await receive(socket, "queued"))[0]


def event(item, request, turn):
    return {"endpoint_id": item.endpoint.endpoint_id, "reply_target": {"request_id": request}, "turn_id": turn}


def complete(bus, item, request, turn, text):
    handle = ResponseHandle(item.endpoint.endpoint_id, {"request_id": request})
    item.send_stream_update(handle, ChannelStreamUpdate(text=text))
    item.send_stream_update(handle, ChannelStreamUpdate(kind=ChannelStreamUpdateKind.DONE, finish_reason="stop"))
    bus.emit("turn.end", {**event(item, request, turn), "status": "success"})


def test_two_phone_queues_and_reload_do_not_cross_route_or_replay_copy(tmp_path):
    async def run():
        async with phones(tmp_path) as (hub, items, devices):
            first, second = items
            bus = CoreEventBus()
            for item in items:
                for topic in ("turn.start", "turn.end"):
                    bus.subscribe(topic, item.on_core_event)
            async with connect(url(hub, first), extra_headers={"Authorization": "Bearer " + first._token}) as a, \
                       connect(url(hub, second), extra_headers={"Authorization": "Bearer " + second._token}) as b:
                await hello(a, devices[0]);await hello(b, devices[1])
                input_a, queued_a = await send(a, "phone A request")
                input_b, queued_b = await send(b, "phone B request")
                assert first.mailbox.drain()[0].event.payload["text"] == "phone A request"
                assert second.mailbox.drain()[0].event.payload["text"] == "phone B request"
                request_a, request_b = queued_a["request_id"], queued_b["request_id"]
                bus.emit("turn.start", event(first, request_a, "turn-a"))
                assert (await receive(a, "turn_started"))[0]["input_ids"] == [input_a]
                bus.emit("turn.start", event(second, request_b, "turn-b"))
                assert (await receive(b, "turn_started"))[0]["input_ids"] == [input_b]
                state = first.export_transport_pending_state()
                json.dumps(state)  # No generation-owned classes cross replacement.
                for topic in ("turn.start", "turn.end"):
                    bus.unsubscribe(topic, first.on_core_event)
                await first.stop_async()
                replacement = endpoint(tmp_path, hub, 0, devices[0])
                replacement.import_transport_pending_state(state)
                await replacement.start_async()
                assert replacement._token == first._token
                for topic in ("turn.start", "turn.end"):
                    bus.subscribe(topic, replacement.on_core_event)
                # The second phone remains connected while the first generation is replaced.
                complete(bus, second, request_b, "turn-b", "B answer")
                reply_b, _ = await receive(b, "reply")
                assert reply_b["text"] == "B answer" and reply_b["input_ids"] == [input_b]
                async with connect(url(hub, replacement), extra_headers={"Authorization": "Bearer " + replacement._token}) as resumed:
                    history = await hello(resumed, devices[0])
                    assert all(row["text"] != "B answer" for row in history["messages"])
                    complete(bus, replacement, request_a, "turn-a", "A answer")
                    reply_a, seen = await receive(resumed, "reply")
                    assert "turn_started" not in seen
                    assert reply_a["text"] == "A answer" and reply_a["input_ids"] == [input_a]
                    _, duplicate = await send(resumed, "phone A request", input_a)
                    assert duplicate["duplicate"] and not replacement.mailbox.has_pending()
                assert not bus.diagnostics
    asyncio.run(run())


def test_credentials_and_device_ownership_are_checked_on_the_real_listener(tmp_path):
    async def run():
        async with phones(tmp_path) as (hub, items, devices):
            first, second = items
            with pytest.raises(InvalidStatusCode) as rejected:
                async with connect(url(hub, first), extra_headers={"Authorization": "Bearer " + second._token}):
                    pass
            assert rejected.value.status_code == 401
            with pytest.raises(InvalidStatusCode) as browser:
                async with connect(url(hub, first), origin="https://example.test", extra_headers={"Authorization": "Bearer " + first._token}):
                    pass
            assert browser.value.status_code == 403
            async with connect(url(hub, first), extra_headers={"Authorization": "Bearer " + first._token}) as wrong:
                await wrong.send(json.dumps({"v": 1, "type": "hello", "device_id": devices[1]}))
                with pytest.raises(ConnectionClosed) as closed:
                    await wrong.recv()
                assert closed.value.code == 1008
    asyncio.run(run())
