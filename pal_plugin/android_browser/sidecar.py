"""Android tool owner. The Companion alone reads paired endpoints and credentials."""
import asyncio
from contextvars import ContextVar
import json
import os
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

from pal.core.module_registry import MODULE_TIER_DETACHABLE
from pal.plugins.image_peer import IMAGE_SERVICE, ImagePeer
from pal.plugins.tool_sidecar import ToolProcess
from pal.plugins_builtin.native_tool_support import mount_native_tool_provider

sys.path.insert(0, str(Path(__file__).resolve().parent))
from pal_android_browser.capabilities import AndroidProvider, image_peer, image_dimensions
from pal_android_browser.client import AndroidError, AndroidHostClient
from pal_android_browser.devices import AndroidDeviceRouter
from pal_android_browser.plugin import configured

BROWSER = "android.browser.v1"
ACTIONS = ("android_devices", "android_apps", "android_focus", "android_observe",
           "android_query", "android_screenshot", "android_act")
paired: ContextVar = ContextVar("paired")


class Paired(AndroidHostClient):
    """Reuse the v1 correlation, rejection and device checks on the private stream."""
    def __init__(self, client, identifier):
        super().__init__(protocol="pal.android.v1")
        self._client = client
        self._device = identifier
        self._loop = asyncio.get_running_loop()

    def _http(self, path, body):
        action = {"/v1/device": "describe", "/v1/control": "control"}[path]
        payload = f"{action} {self._device}\n".encode("ascii") + (body or b"")
        # The synchronous codec runs on a worker. Only the SDK loop touches
        # the peer stream. Never retry an operation after a broken receipt.
        try:
            request = self._client.call(payload, timeout=100)
            raw = asyncio.run_coroutine_threadsafe(request, self._loop).result()
            result = json.loads(raw)
            if isinstance(result, dict):
                return result
        except (OSError, RuntimeError, ValueError, TimeoutError, EOFError, BufferError) as exc:
            raise AndroidError("Phone response unavailable. Check device and pairing state.") from exc
        raise AndroidError("Invalid phone response")


class Router(AndroidDeviceRouter):
    def _clients(self):
        clients = paired.get()
        if clients is None and self.fallback is None:
            raise AndroidError("Companion unavailable. Check the channel and android.browser.v1 grant.",
                               details={"receipt_protocol": "pal.android.v1", "effect": "none"})
        return clients or {}

    def _probe(self, client):
        return client


def custody(result):
    port = image_peer.get()
    if port and (result.structured or {}).get("artifact_id"):
        handle = port.custody(result)
        if not handle:
            raise ValueError("Missing screenshot receipt")
        return handle
    return None


def register(add, root, _policy):
    browser = AndroidProvider(Router(root, fallback=configured(root)), runtime_root=root)
    return mount_native_tool_provider(
        add, browser, module_id="android_browser", lifecycle_scope=MODULE_TIER_DETACHABLE,
        detachable=True, actions=ACTIONS, run_coroutines=True,
        custody={"android_screenshot": custody, "android_act": lambda _: None},
    )


class Android(ToolProcess):
    async def call(self, data, handler):
        clients = None
        try:
            channel = await self.peers.acquire(BROWSER)
        except LookupError:
            pass
        else:
            entries = json.loads(await channel.call(b"devices"))
            clients = {key: (name, Paired(channel, key)) for key, name in entries}
        alias = data["alias"]
        images = {}
        port = None
        if alias in {"android_screenshot", "android_act"}:
            needed = {item["image"] for item in data["arguments"].get("steps", [])
                      if isinstance(item, dict) and isinstance(item.get("image"), str)}
            if needed or alias == "android_screenshot":
                try:
                    port = ImagePeer(await self.peers.acquire(IMAGE_SERVICE), data["turn"])
                except LookupError:
                    pass
                if port:
                    for key in needed:
                        try:
                            images[key] = await port.coordinates(key)
                        except (LookupError, RuntimeError, ValueError, OSError, EOFError):
                            # convert_steps rejects missing references before any act.
                            break
        roster = paired.set(clients)
        dimensions = image_dimensions.set(images)
        target = image_peer.set(port)

        async def dispatch(args, context):
            if alias == "android_screenshot":
                return await handler(args, context)
            return await asyncio.to_thread(handler, args, context)

        try:
            return await super().call(data, dispatch)
        finally:
            image_peer.reset(target)
            image_dimensions.reset(dimensions)
            paired.reset(roster)


def serve(root):
    service = Android("android_browser", root, register)
    service.peers.required.update((BROWSER, IMAGE_SERVICE))
    service.run()


if __name__ == "__main__":
    if sys.argv[1:] == ["--describe"]:
        with TemporaryDirectory() as root:
            serve(Path(root))
    else:
        serve(Path(os.environ["PAL_PLUGIN_STATE"]))
