from __future__ import annotations

import asyncio
import hmac
import json
import os
import secrets
from dataclasses import dataclass, field
from http import HTTPStatus
from pathlib import Path

from websockets.legacy.server import serve
from websockets.exceptions import ConnectionClosed

from pal.channel.channel_endpoint_queue_base import ChannelEndpointQueueBase
from pal.channel.contracts import ChannelDeliveryError, ChannelStreamUpdate, ResponseHandle
from pal.shared import ChannelStreamUpdateKind, EventKind

from .journal import Journal, project
from .protocol import Ack, Hello, Input, InputSource, SpeechAck, StopSpeech, decode, frame
from .speech import FORMAT, SpeechSession
from .turns import ReplyJoin, TextDelta, SegmentEnd, StreamFailure
from .hub import CompanionHub
from .pairing import atomic_private_bytes
from .activity import ActivityProjection


@dataclass
class CompanionEndpoint(ChannelEndpointQueueBase):
    data_root: Path | None = None
    binding_metadata: dict = field(default_factory=dict)
    hub: CompanionHub | None = field(default=None, repr=False)
    _joins: dict[str, ReplyJoin] = field(default_factory=dict, init=False)
    _requests: dict[str, str] = field(default_factory=dict, init=False)
    _loop: asyncio.AbstractEventLoop | None = field(default=None, init=False)
    _server: object | None = field(default=None, init=False)
    _peer: object | None = field(default=None, init=False)
    _outgoing: asyncio.Queue | None = field(default=None, init=False)
    _journal: Journal | None = field(default=None, init=False)
    _token: str = field(default="", init=False, repr=False)
    _device: str = field(default="", init=False)
    _features: tuple[str, ...] = field(default=(), init=False)
    _activity: ActivityProjection = field(default_factory=ActivityProjection, init=False)
    _activity_dirty: bool = field(default=True, init=False)
    _commands_dirty: bool = field(default=True, init=False)

    async def start_async(self) -> None:
        assert self.data_root is not None
        self.data_root.mkdir(parents=True, exist_ok=True)
        token_file = self.data_root/"token"
        if not token_file.exists():
            atomic_private_bytes(token_file, secrets.token_urlsafe(32).encode("utf-8"))
        self._token = token_file.read_text().strip()
        if len(self._token) < 32:
            raise ValueError("native companion token is too short")
        device_file = self.data_root/"device"
        self._device = device_file.read_text().strip() if device_file.exists() else self.binding_metadata.get("device_id", "")
        self._journal = Journal(self.data_root/"view.jsonl")
        self._loop = asyncio.get_running_loop()
        if self.hub is not None:
            await self.hub.attach(self)
            return
        self._server = await serve(self._connection, self.binding_metadata.get("bind_host", "127.0.0.1"),
                                   int(self.binding_metadata.get("bind_port", 8767)),
                                   process_request=self._authorize, max_size=65536, max_queue=16,
                                   ping_interval=20, ping_timeout=20, close_timeout=1)

    async def stop_async(self) -> None:
        if self._peer is not None:
            await self._peer.close(1001, "channel stopping")
        if self.hub is not None:
            await self.hub.detach(self)
        if self._server is not None:
            self._server.close(); await self._server.wait_closed()
        self._server = None; self._peer = None; self._outgoing = None; self._loop = None
        self._joins.clear(); self._requests.clear()

    async def _authorize(self, path, headers):
        if path != self.binding_metadata.get("channel_path", "/v1/channel"):
            return HTTPStatus.NOT_FOUND, [], b"unknown channel path"
        if not hmac.compare_digest(headers.get("Authorization", ""), "Bearer "+self._token):
            return HTTPStatus.UNAUTHORIZED, [], b"unauthorized"
        return None

    async def _connection(self, socket, path) -> None:
        try:
            hello = decode(await asyncio.wait_for(socket.recv(), 5))
            if not isinstance(hello, Hello) or self._peer is not None:
                await socket.close(1008, "one native device owns this endpoint"); return
            if self._device and hello.device_id != self._device:
                await socket.close(1008, "device does not own this endpoint"); return
            if not self._device:
                self._device = hello.device_id
                path = self.data_root/"device"; atomic_private_bytes(path, self._device.encode("utf-8"))
            self._peer = socket; self._outgoing = asyncio.Queue(maxsize=128)
            self._features = hello.features
            self._activity_dirty = True; self._commands_dirty = True
            await socket.send(json.dumps(self._journal.history(), ensure_ascii=False))
            for packet in self._journal.pending.values():
                await socket.send(json.dumps(packet, ensure_ascii=False))
            audio = SpeechSession(socket) if getattr(socket, "request_headers", {}).get("X-Pal-Speech") == FORMAT else None
            async def writer():
                while True:
                    packet = await self._outgoing.get()
                    if packet is not None:
                        if audio:
                            packet = audio.offer(packet)
                        await socket.send(json.dumps(packet, ensure_ascii=False))
                    if self._activity_dirty and "activity.v1" in self._features:
                        self._activity_dirty = False
                        await socket.send(json.dumps(self._activity.frame(), ensure_ascii=False))
                    if self._commands_dirty and "commands.v1" in self._features:
                        self._commands_dirty = False
                        await socket.send(json.dumps(frame("commands", commands=list(self._control_commands_manifest)[:100]), ensure_ascii=False))
            self._wake_display()
            task = asyncio.create_task(writer())
            try:
                async for raw in socket:
                    try:
                        value = decode(raw)
                        match value:
                            case StopSpeech(delivery_id=delivery):
                                if audio and audio.active == delivery:
                                    await audio.stop()
                            case Ack(delivery_id=delivery) | SpeechAck(delivery_id=delivery):
                                if audio:
                                    await audio.acknowledge(delivery, isinstance(value, SpeechAck))
                                self._journal.acknowledge(delivery)
                            case Input():
                                await self._input(value, audio)
                            case Hello():
                                raise ValueError("hello may only open a connection")
                    except (ValueError, BufferError) as error:
                        await socket.send(json.dumps(frame("error", code="rejected", message=str(error))))
            finally:
                if audio:
                    await audio.stop()
                task.cancel(); await asyncio.gather(task, return_exceptions=True)
        except (ValueError, asyncio.TimeoutError):
            await socket.close(1008, "invalid native channel handshake")
        except ConnectionClosed:
            # Network loss and explicit lifecycle shutdown are normal cleanup.
            pass
        finally:
            if self._peer is socket:
                self._peer = None; self._outgoing = None; self._features = ()

    async def _admit(self, value: Input, request: str) -> bool:
        return self.accept_raw({"text": value.text, "request_id": request, "source": value.source.value},
                               event_kind=EventKind.USER_MESSAGE, correlation_id=request,
                               reply_target={"request_id": request, "device_id": self._device}) is not None

    async def _input(self, value: Input, audio: SpeechSession | None = None) -> None:
        if len(self._requests) >= 16 or len(self._journal.pending) >= 96:
            raise BufferError("native channel input queue is full")
        request, fresh = self._journal.claim(value)
        if not fresh:
            self._publish(frame("queued", input_id=value.input_id, request_id=request, duplicate=True)); return
        if audio and value.source == InputSource.VOICE:
            audio.voice.append(value.input_id)
        self._requests[request] = value.input_id
        self._joins[request] = ReplyJoin(inputs={value.input_id})
        try:
            accepted = await self._admit(value, request)
        except ChannelDeliveryError:
            accepted = False
        if not accepted:
            joined = self._joins[request]
            joined.ended = "failed"
            joined.final = "Pal did not accept this message. Check the channel and send again."
            self._complete(request, joined)
            return
        self._publish(frame("queued", input_id=value.input_id, request_id=request, duplicate=False))

    def normalize_raw(self, payload):
        return {"text": payload["text"], "request_id": payload["request_id"],
                "session_id": self.endpoint.binding_key, "device_id": self._device}

    def supports_stream_delivery(self) -> bool:
        return True

    def _schedule(self, operation, *args):
        if self._loop is None:
            raise ChannelDeliveryError("native channel is stopped", reason="endpoint_stopped")
        self._loop.call_soon_threadsafe(operation, *args)

    def send_stream_update(self, response_handle: ResponseHandle, update: ChannelStreamUpdate) -> None:
        request = str(response_handle.reply_target.get("request_id", ""))
        self._schedule(self._stream, request, update)

    def _stream(self, request: str, update: ChannelStreamUpdate) -> None:
        joined = self._joins.get(request)
        if joined is not None:
            match update.kind:
                case ChannelStreamUpdateKind.TEXT_DELTA:
                    joined.accept(TextDelta(update.text))
                case ChannelStreamUpdateKind.MESSAGE:
                    if update.message is not None:
                        joined.accept(TextDelta(update.message.text))
                case ChannelStreamUpdateKind.DONE:
                    joined.accept(SegmentEnd(update.finish_reason or "stop"))
                case ChannelStreamUpdateKind.ERROR:
                    joined.accept(StreamFailure(update.error_text))
                case _:
                    pass
            self._complete(request, joined)

    def send_reply(self, response_handle: ResponseHandle, text: str) -> None:
        request = str(response_handle.reply_target.get("request_id", ""))
        self._schedule(self._reply, request, text)

    def _reply(self, request, text):
        joined = self._joins.get(request)
        if joined is not None and not joined.turn_id:
            # Deterministic controls and admission rejections have no LLM turn.
            joined.final = text; joined.ended = "success"
            self._complete(request, joined)
        elif joined is None and text.strip():
            self._publish(frame("notice", text=text))
        # Model turns still join stream completion with turn.end.

    def send_status(self, response_handle, kind, payload):
        if kind == "control_catalog":
            self.apply_control_catalog(payload)

    def apply_control_catalog(self, payload):
        super().apply_control_catalog(payload)
        if self._loop is not None:
            self._schedule(self._display_catalog)

    def _display_catalog(self):
        self._commands_dirty = True
        self._wake_display()

    def on_runtime_state(self, state):
        if self._loop is not None:
            self._schedule(self._display_runtime, dict(state))

    def _display_runtime(self, state):
        self._activity.snapshot(state)
        self._activity_dirty = True
        self._wake_display()

    def _wake_display(self):
        if self._features and self._outgoing is not None and self._outgoing.empty():
            self._outgoing.put_nowait(None)

    def on_core_event(self, topic, event):
        if self._loop is not None:
            self._schedule(self._display_event, topic, dict(event))
        if self._loop is not None and topic in {"turn.start", "turn.end", "turn.input_admitted"}:
            self._schedule(self._core, topic, dict(event))

    def _display_event(self, topic, event):
        self._activity.event(topic, event)
        self._activity_dirty = True
        self._wake_display()

    def _owns_reply(self, event):
        return event.get("reply_endpoint_id") == self.endpoint.endpoint_id

    def _core(self, topic: str, event: dict) -> None:
        if topic == "turn.input_admitted":
            request = str(event.get("request_id", "")); target = str(event.get("reply_request_id", ""))
            input_id = self._requests.get(request)
            if not input_id or event.get("endpoint_id") != self.endpoint.endpoint_id:
                return
            if not self._owns_reply(event):
                self._publish(frame("routed", input_id=input_id, endpoint_id=event.get("reply_endpoint_id", "")))
                self._requests.pop(request, None); self._joins.pop(request, None); return
            joined = self._joins.setdefault(target, ReplyJoin())
            joined.inputs.add(input_id); joined.turn_id = str(event.get("turn_id", ""))
            self._publish(frame("admitted", input_id=input_id, request_id=target, turn_id=joined.turn_id))
            return
        if event.get("endpoint_id") != self.endpoint.endpoint_id:
            return
        target = event.get("reply_target")
        request = str(target.get("request_id", "")) if isinstance(target, dict) else ""
        joined = self._joins.get(request)
        if joined is None:
            return
        joined.turn_id = str(event.get("turn_id", ""))
        if topic == "turn.start":
            # A live cue, never journaled or replayed on reconnect. The phone
            # correlates input ids to its own current voice submissions.
            if "radio.v1" in self._features and self._outgoing is not None and not self._outgoing.full():
                self._outgoing.put_nowait(frame("turn_started", request_id=request, input_ids=sorted(joined.inputs)))
            for input_id in joined.inputs:
                self._publish(frame("admitted", input_id=input_id, request_id=request, turn_id=joined.turn_id))
        else:
            joined.ended = str(event.get("status", "failed")); self._complete(request, joined)

    def _complete(self, request: str, joined: ReplyJoin):
        if not joined.ready():
            return
        text = joined.final or ""
        packet = frame("reply", request_id=request, turn_id=joined.turn_id, input_ids=sorted(joined.inputs),
                       status=joined.ended, text=text)
        self._publish(packet)
        self._journal.append({"op": "view", "message": {"id": request, "role": "assistant", "text": project({"text": text})["text"],
                                                      "truncated": len(text)>8192, "input_ids": sorted(joined.inputs)}})
        joined.emitted = True
        for source in list(self._requests):
            if self._requests[source] in joined.inputs:
                self._requests.pop(source, None); self._joins.pop(source, None)
        self._joins.pop(request, None)

    def _publish(self, value: dict):
        packet = self._journal.outgoing(value)
        if self._outgoing is not None:
            self._outgoing.put_nowait(packet)

    def export_transport_pending_state(self) -> object:
        # Only plain immutable values cross plugin generations, never class
        # instances owned by the retiring generation.
        return {"v": 1, "requests": dict(self._requests), "joins": {
            request: {"inputs": sorted(join.inputs), "turn_id": join.turn_id,
                      "partial": join.partial, "final": join.final, "ended": join.ended,
                      "emitted": join.emitted} for request, join in self._joins.items()}}

    def import_transport_pending_state(self, state: object | None) -> None:
        if state is None:
            return
        if not isinstance(state, dict) or state.get("v") != 1 or set(state) != {"v", "requests", "joins"}:
            raise TypeError("native channel requires versioned pending state")
        requests, joins = state["requests"], state["joins"]
        if not isinstance(requests, dict) or not isinstance(joins, dict):
            raise TypeError("invalid native pending maps")
        restored = {}
        for request, join in joins.items():
            if not isinstance(request, str) or not isinstance(join, dict) or set(join) != {"inputs", "turn_id", "partial", "final", "ended", "emitted"}:
                raise TypeError("invalid native pending join")
            if (not isinstance(join["inputs"], list) or any(not isinstance(item, str) for item in join["inputs"])
                    or any(not isinstance(join[key], str) for key in ("turn_id", "partial"))
                    or any(join[key] is not None and not isinstance(join[key], str) for key in ("final", "ended"))
                    or type(join["emitted"]) is not bool):
                raise TypeError("invalid native pending values")
            restored[request] = ReplyJoin(**{**join, "inputs": set(join["inputs"])})
        if any(not isinstance(key, str) or not isinstance(value, str) for key, value in requests.items()):
            raise TypeError("invalid native pending requests")
        self._requests.update(requests); self._joins.update(restored)

    def clear_transport_pending_state(self) -> None:
        self._requests.clear(); self._joins.clear()

    def inspect_health(self):
        listening = self._server is not None if self.hub is None else (
            self.hub.server is not None and self.hub.endpoints.get(self.binding_metadata.get("channel_path", "/v1/channel")) is self)
        return {"healthy": listening, "connected": self._peer is not None,
                "pending_inputs": len(self._requests), "pending_deliveries": len(self._journal.pending) if self._journal else 0}

    def inspect_auth_state(self):
        return {"requires_auth": True, "token_present": bool(self._token), "device_bound": bool(self._device)}

    def derive_default_reply_target(self):
        return {"device_id": self._device} if self._device else {}
