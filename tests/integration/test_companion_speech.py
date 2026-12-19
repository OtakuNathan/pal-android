"""Synthetic Companion audio, without a model, real device, or speech service."""
import asyncio
import json
from types import SimpleNamespace
from uuid import UUID, uuid4

import pytest
from websockets.legacy.client import connect

from android_companion import speech
from android_companion.endpoint import CompanionEndpoint
from android_companion.protocol import decode
from pal.channel.contracts import EndpointConfig


class FixtureEndpoint(CompanionEndpoint):
    async def _admit(self, value, request):
        joined = self._joins[request]
        joined.final = value.text
        joined.ended = "failed" if value.text == "failure" else "success"
        asyncio.get_running_loop().call_soon(self._complete, request, joined)
        return True


def test_audio_is_connection_local_and_requested_once(tmp_path, monkeypatch):
    calls = []
    cancelled = asyncio.Event()

    class Voice:
        def __init__(self, text, voice, rate):
            calls.append(text)
            self.text = text

        async def stream(self):
            if self.text == "error":
                raise OSError("private")
            yield {"type": "audio", "data": b"A" * 144}
            if self.text == "cancel":
                try:
                    await asyncio.Event().wait()
                finally:
                    cancelled.set()

    monkeypatch.setattr(speech, "edge_tts", SimpleNamespace(Communicate=Voice))

    async def run():
        ep = FixtureEndpoint(endpoint=EndpointConfig("phone", "android_companion", "phone:test"),
                             data_root=tmp_path, binding_metadata={"bind_port": 0})
        await ep.start_async()
        url = f"ws://127.0.0.1:{ep._server.sockets[0].getsockname()[1]}/v1/channel"
        headers = {"Authorization": "Bearer " + ep._token}
        hello = json.dumps(dict(v=1, type="hello", device_id=str(uuid4())))

        async def submit(ws, text, source="voice"):
            await ws.send(json.dumps(dict(v=1, type="input", input_id=str(uuid4()), text=text, source=source)))
            queued = json.loads(await ws.recv())
            await ack(ws, queued, "ack")
            return json.loads(await ws.recv())

        async def ack(ws, packet, kind):
            await ws.send(json.dumps(dict(v=1, type=kind, delivery_id=packet["delivery_id"])))

        try:
            async with connect(url, extra_headers=headers) as ws:
                await ws.send(hello)
                await ws.recv()
                old = await submit(ws, "old")
                assert "speech" not in old
            while ep._peer is not None:
                await asyncio.sleep(0.01)
            headers["X-Pal-Speech"] = speech.FORMAT
            async with connect(url, extra_headers=headers) as ws:
                await ws.send(hello)
                await ws.recv()
                assert json.loads(await ws.recv()) == old
                await ack(ws, old, "speech_ack")
                for text, source in (("typed", "text"), ("failure", "voice"), ("OVER", "voice")):
                    reply = await submit(ws, text, source)
                    assert "speech" not in reply
                    await ack(ws, reply, "ack")
                muted = await submit(ws, "muted")
                await ack(ws, muted, "ack")
                for text in ("你好，OVER。", "error", "cancel"):
                    reply = await submit(ws, text)
                    assert reply["speech"] == speech.FORMAT
                    key = UUID(reply["delivery_id"]).bytes
                    await ack(ws, reply, "speech_ack")
                    await ack(ws, reply, "speech_ack")
                    if text == "error":
                        assert await ws.recv() == key + b"\x02"
                        continue
                    assert await ws.recv() == key + b"\x01" + b"A" * 144
                    if text == "cancel":
                        await ack(ws, reply, "speech_stop")
                        await cancelled.wait()
                    else:
                        assert await ws.recv() == key + b"\x00"
                assert calls == ["你好", "error", "cancel"]
                assert "speech" not in ep._journal.path.read_text()
                cancelled.clear()
                reply = await submit(ws, "cancel")
                await ack(ws, reply, "speech_ack")
                assert (await ws.recv())[16] == 1
            await cancelled.wait()
        finally:
            await ep.stop_async()

    asyncio.run(asyncio.wait_for(run(), 8))


def test_speech_cannot_supply_arbitrary_text():
    with pytest.raises(ValueError):
        decode(json.dumps(dict(v=1, type="speech_ack", delivery_id=str(uuid4()), text="arbitrary")))
