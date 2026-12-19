"""Ephemeral per-connection audio. Never replay audio from the delivery journal."""
import asyncio
from collections import deque
import logging
import re
from uuid import UUID

from websockets.exceptions import ConnectionClosed

try:
    import edge_tts
except ModuleNotFoundError as error:
    if error.name != "edge_tts":
        raise
    edge_tts = None

_LOG = logging.getLogger(__name__)
FORMAT = "yunxi-mp3-v1"
_MAX = 16 * 1024 * 1024


class SpeechSession:
    def __init__(self, socket):
        self.socket = socket
        self.voice = deque(maxlen=128)
        self.offers = {}
        self.task = None
        self.active = None

    def offer(self, packet):
        if packet["type"] != "reply":
            return packet
        relevant = False
        for item in packet["input_ids"]:
            if item in self.voice:
                self.voice.remove(item)
                relevant = True
        if not relevant or packet["status"] != "success" or packet["truncated"]:
            return packet
        text = re.sub(r"[\s，,。.!！:：]*\bover[\s，,。.!！:：]*$", "", packet["text"].strip(), flags=re.I).strip()
        if not text or edge_tts is None or len(self.offers) >= 128:
            return packet
        self.offers[packet["delivery_id"]] = text
        return {**packet, "speech": FORMAT}

    async def acknowledge(self, delivery, play):
        text = self.offers.pop(delivery, None)
        if play and text:
            await self.stop()
            self.active = delivery
            self.task = asyncio.create_task(self._stream(UUID(delivery).bytes, text))

    async def stop(self):
        if self.task is not None:
            self.task.cancel()
            await asyncio.gather(self.task, return_exceptions=True)
            self.task = self.active = None

    async def _stream(self, key, text):
        try:
            async with asyncio.timeout(120):
                total = 0
                voice = edge_tts.Communicate(text, "zh-CN-YunxiNeural", rate="+0%")
                async for part in voice.stream():
                    if part["type"] != "audio":
                        continue
                    data = part["data"]
                    total += len(data)
                    if total > _MAX:
                        raise ValueError("speech too long")
                    for offset in range(0, len(data), 8192):
                        await self.socket.send(key + b"\x01" + data[offset:offset+8192])
                        await asyncio.sleep(0)
                if not total:
                    raise ValueError("empty speech")
                await self.socket.send(key + b"\x00")
        except ConnectionClosed:
            return
        except Exception as error:
            _LOG.warning("Companion speech failed (%s)", type(error).__name__)
            try:
                await self.socket.send(key + b"\x02")
            except ConnectionClosed:
                pass
