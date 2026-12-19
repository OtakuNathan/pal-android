"""Per-device transport and durable response projection in the Companion sidecar."""
from pal.channel.contracts import ChannelDeliveryError, ResponseHandle
from pal.channel.native_physical_queue import NativeFrame

from .endpoint import CompanionEndpoint


class ResidentEndpoint(CompanionEndpoint):
    def on_core_event(self, topic, event):
        # Observations are lossy. Only terminal presentation owns the reply.
        self._display_event(topic, event)
        if topic in {"turn.start", "turn.input_admitted"}:
            self._core(topic, event)

    def _owns_reply(self, event):
        # Devices share the native endpoint but never each other's response journals.
        return super()._owns_reply(event) and event.get("reply_request_id") in self._joins

    async def _admit(self, value, request):
        return await self.hub.admit(self._device, request, value.text)

    async def present(self, handle: ResponseHandle, frames: tuple[NativeFrame, ...], kind: str) -> None:
        request = handle.reply_target.get("request_id")
        joined = self._joins.get(request)
        if joined is None or handle.reply_target.get("device_id") != self._device:
            raise _refused("companion_target")
        if kind not in {"preview", "terminal"}:
            raise _refused("companion_kind")
        text = joined.partial
        failure = None
        for item in frames:
            match item:
                case ("text", chunk):
                    text = (text + chunk)[:8193]
                case ("message_end",):
                    text = ""
                case ("failure", _, message) if kind == "terminal":
                    failure = message or "Pal request failed."
                case ("complete", scope, reason) if kind == "terminal":
                    if scope == "control" and reason != "stop" and not failure:
                        failure = text or f"Control ended: {reason}"
                case _:
                    raise _refused("companion_frame")
        if kind == "preview":
            joined.partial = text
            return
        joined.ended = "failed" if failure else "success"
        joined.final = failure or text
        self._complete(request, joined)


def _refused(reason: str) -> ChannelDeliveryError:
    return ChannelDeliveryError("Companion delivery refused", permanent=True, reason=reason)
