"""The resident owns ingress and reply routing. The sidecar owns the phones."""
from __future__ import annotations

import asyncio
import logging
import socket
import sys
from pathlib import Path

from pal.channel.channel_endpoint_queue_base import ChannelEndpointQueueBase
from pal.channel.contracts import ChannelDeliveryError, EndpointConfig
from pal.channel.native_endpoint_adapter import NativeEndpointAdapter
from pal.channel.native_endpoint_record import read_physical_endpoint
from pal.channel.native_physical_provider import CommandMenu, IngressOffer, PhysicalBinding, PhysicalRegistration
from pal.channel.native_physical_queue import NativeFrame
from pal.foundation.sidecar import pack_sidecar_message, python_subprocess_env, read_sidecar_message
from pal.shared import EventKind
from pal.shared.agent_io import ChannelEnvelope, ResponseHandle

_PROVIDER = "android_companion"
_VERSION = "0.4.0"
_LOG = logging.getLogger(__name__)


class Bridge(ChannelEndpointQueueBase):
    child = writer = pump = pending = None
    port = None

    def normalize_raw(self, payload):
        return {"text": payload["text"]}

    def send_reply(self, response_handle, text):
        raise ChannelDeliveryError("Companion requires native presentation", reason="native_only")

    def inspect_health(self):
        return {"healthy": self.pump is not None and not self.pump.done()}

    def inspect_auth_state(self):
        return {"requires_auth": True}

    async def start_async(self):
        parent, child = socket.socketpair()
        with child:
            try:
                self.child = await asyncio.create_subprocess_exec(
                    sys.executable, "-m", "android_companion.sidecar", str(child.fileno()),
                    cwd=Path(__file__).parent.parent, pass_fds=(child.fileno(),),
                    env=python_subprocess_env(), stdin=asyncio.subprocess.DEVNULL,
                )
            except BaseException:
                parent.close()
                raise
        reader, self.writer = await asyncio.open_connection(sock=parent)
        self.send("start", **self.config)
        ready = await read_sidecar_message(reader)
        if ready.get("kind") != "ready":
            raise RuntimeError("Companion startup failed")
        self.port = ready["port"]
        self.pump = asyncio.create_task(self.receive(reader))

    def send(self, kind, **data):
        if not self.writer or self.writer.is_closing():
            raise ConnectionError("Companion sidecar unavailable")
        if self.writer.transport.get_write_buffer_size() > 1024 * 1024:
            raise BufferError("Companion RPC backlog full")
        self.writer.write(pack_sidecar_message({"kind": kind, **data}))

    async def receive(self, reader):
        try:
            while True:
                msg = await read_sidecar_message(reader)
                if msg["kind"] == "receipt" and self.pending and not self.pending.done():
                    self.pending.set_result(msg["ok"])
                elif msg["kind"] == "input":
                    request = msg["request"]
                    try:
                        accepted = self.accept_raw(
                            {"text": msg["text"]}, event_kind=EventKind.USER_MESSAGE,
                            correlation_id=request, reply_target={"request_id": request, "device_id": msg["device"]},
                        ) is not None
                    except ChannelDeliveryError:
                        accepted = False
                    self.send("admission", request=request, accepted=accepted)
                else:
                    raise ValueError("Unexpected Companion RPC")
        except asyncio.IncompleteReadError:
            if not self.writer.is_closing():
                _LOG.error("Companion sidecar disconnected")
        finally:
            if self.pending and not self.pending.done():
                self.pending.set_exception(ConnectionError("Companion disconnected"))
            self.writer.close()

    def observe(self, topic, event):
        if not self.inspect_health()["healthy"]:
            return
        try:
            self.send("event", topic=topic, event=event)
        except (BufferError, ConnectionError):
            _LOG.warning("Companion observation unavailable")

    def on_core_event(self, topic, event):
        if topic in {"turn.start", "turn.end", "turn.input_admitted", "turn.tool_call_before",
                     "turn.tool_call_after", "turn.tool_call_failed"}:
            keys = ("turn_id", "endpoint_id", "request_id", "reply_endpoint_id", "reply_request_id",
                    "tool_name", "tool_call_id", "call_id", "name")
            data = {key: event[key] for key in keys if key in event}
            if event.get("endpoint_id") == self.endpoint.endpoint_id:
                data["reply_target"] = {"request_id": (event.get("reply_target") or {}).get("request_id")}
            self.observe(topic, data)

    def on_runtime_state(self, state):
        self.observe("snapshot", {"turns": [{"turn_id": t["turn_id"]} for t in state.get("turns", [])],
                                  **{k: bool(state.get(k)) for k in ("sleeping", "failures", "safe_modes")}})

    async def stop_async(self):
        if self.writer:
            self.writer.close()
        if self.child:
            try:
                await asyncio.wait_for(self.child.wait(), 6)
            except TimeoutError:
                self.child.kill()
                await self.child.wait()
                raise
        if self.pump:
            await self.pump


class CompanionPhysical(NativeEndpointAdapter):
    def __init__(self, binding: PhysicalBinding, offer: IngressOffer):
        if (binding.provider, binding.kind, binding.version) != (_PROVIDER, _PROVIDER, _VERSION):
            raise ValueError("Companion declaration differs")
        record = read_physical_endpoint(binding)
        bridge = Bridge(EndpointConfig(endpoint_id=record.endpoint_id, channel_kind=record.channel_kind,
                                       binding_key=record.binding_key, send_policy=dict(record.send_policy_blob or {})),
                        paired=True)
        bridge.config = dict(root=str(binding.runtime_root), endpoint=binding.endpoint,
                             metadata=dict(record.binding_metadata or {}), menu=binding.command_menu)
        if binding.endpoint_record is not None:
            bridge.config["bindings"] = binding.bindings
        self.bridge = bridge
        super().__init__(binding, bridge, offer, self._project, self._present)

    def _project(self, envelope: ChannelEnvelope) -> tuple[str, str]:
        text = envelope.event.payload["text"]
        if not isinstance(text, str) or not text.strip() or "\0" in text:
            raise ChannelDeliveryError("Invalid phone input", reason="companion_input")
        return f"{self.binding.endpoint}:{envelope.response_handle.reply_target['device_id']}", text

    async def _present(self, handle: ResponseHandle, frames: tuple[NativeFrame, ...], kind: str):
        bridge = self.bridge
        if bridge.pending is not None:
            raise RuntimeError("Concurrent Companion presentation")
        bridge.pending = asyncio.get_running_loop().create_future()
        try:
            bridge.send("present", target=handle.reply_target, frames=frames, mode=kind)
            accepted = await asyncio.wait_for(bridge.pending, 8)
        except BaseException:
            bridge.writer.close()  # never attribute a late receipt to a later request
            raise
        finally:
            bridge.pending = None
        if not accepted:
            raise ChannelDeliveryError("Companion presentation refused", reason="companion_refused")


async def _menu(provider: CompanionPhysical, commands: CommandMenu):
    provider.bridge.send("menu", menu=commands)


def native_registration():
    return PhysicalRegistration(_PROVIDER, _VERSION, (_PROVIDER,), CompanionPhysical,
                                lifecycle_seconds=15.0, menu_update=_menu)
