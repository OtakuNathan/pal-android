"""One listener, independently bound phone channels, and a short pairing window."""
from __future__ import annotations

import asyncio
import json
from http import HTTPStatus

from websockets.legacy.server import serve

from .pairing import DeviceRegistry, PairingGate, PairRequest, tailscale_peer


class CompanionHub:
    def __init__(self, runtime_root, manager, *, bind_host="0.0.0.0", bind_port=8767, resolve_peer=tailscale_peer):
        self.registry = DeviceRegistry(runtime_root)
        self.manager = manager
        self.bind_host, self.bind_port = bind_host, bind_port
        self.resolve_peer = resolve_peer
        self.gate = PairingGate()
        self.endpoints = {}
        self.server = None
        self.lifecycle_lock = asyncio.Lock()
        self.pairing_lock = asyncio.Lock()

    async def attach(self, endpoint):
        async with self.lifecycle_lock:
            path = endpoint.binding_metadata.get("channel_path", "/v1/channel")
            if path in self.endpoints and self.endpoints[path] is not endpoint:
                raise ValueError("phone channel path already owns a transport")
            self.endpoints[path] = endpoint
            try:
                if self.server is None:
                    self.server = await serve(self._connection, self.bind_host, self.bind_port,
                                              process_request=self._authorize, max_size=65536, max_queue=16,
                                              ping_interval=20, ping_timeout=20, close_timeout=1)
            except BaseException:
                self.endpoints.pop(path, None)
                raise

    async def detach(self, endpoint):
        async with self.lifecycle_lock:
            path = endpoint.binding_metadata.get("channel_path", "/v1/channel")
            if self.endpoints.get(path) is endpoint:
                del self.endpoints[path]
            if not self.endpoints and self.server is not None:
                self.server.close()
                await self.server.wait_closed()
                self.server = None

    async def _authorize(self, path, headers):
        if "Origin" in headers:
            return HTTPStatus.FORBIDDEN, [], b"browser pairing is not supported"
        if path == "/v1/pair":
            return None
        endpoint = self.endpoints.get(path)
        if endpoint is None:
            return HTTPStatus.NOT_FOUND, [], b"unknown channel"
        return await endpoint._authorize(path, headers)

    async def _connection(self, socket, path):
        if path != "/v1/pair":
            endpoint = self.endpoints.get(path)
            if endpoint is None:
                await socket.close(1008, "channel detached")
                return
            await endpoint._connection(socket, path)
            return
        try:
            request = PairRequest.decode(await asyncio.wait_for(socket.recv(), 10))
            async with self.pairing_lock:
                self.gate.consume(request.code)
                peer = await self.resolve_peer(socket.remote_address[0])
                device = self.registry.candidate(request, peer)
                endpoint = await self._register(device)
                # A successful reply means the channel and backend are both durable.
                self.registry.save(device)
                await socket.send(json.dumps({"v": 1, "type": "paired", "device_id": device.device_id,
                                              "channel_path": device.channel_path,
                                              "channel_token": endpoint._token,
                                              "phone_host": peer.dns_name}))
        except (ValueError, OSError, asyncio.TimeoutError, RuntimeError):
            # Never echo request material, bearer tokens, CLI output or addresses.
            await socket.send(json.dumps({"v": 1, "type": "pair_error",
                                          "message": "配对未完成；请确认两端已连接 Tailscale，并重新获取配对码。"}))
        finally:
            await socket.close()

    async def _register(self, device):
        def attach():
            record = self.manager.repository.get(device.endpoint_id)
            if record is not None and (record.channel_kind != "android_companion" or not record.enabled or record.detached_at is not None):
                raise ValueError("existing device channel is unavailable; explicit management is required")
            if record is None:
                self.manager.repository.upsert(
                    endpoint_id=device.endpoint_id, channel_kind="android_companion",
                    binding_key="phone:" + device.device_id, enabled=True,
                    binding_metadata={"channel_path": device.channel_path, "device_id": device.device_id},
                )
            result = self.manager.attach_endpoint(device.endpoint_id)
            if result.status.value != "ok":
                raise RuntimeError("could not attach paired phone channel")
        await asyncio.to_thread(attach)
        # Channel lifecycle startup is asynchronous; do not acknowledge metadata alone.
        async with asyncio.timeout(10):
            while device.channel_path not in self.endpoints:
                await asyncio.sleep(.02)
        return self.endpoints[device.channel_path]
