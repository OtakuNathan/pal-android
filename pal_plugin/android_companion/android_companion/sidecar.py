"""One Companion listener, private pairing RPC, and per-phone delivery journals."""
from __future__ import annotations

import asyncio
from contextlib import closing
import json
import os
from pathlib import Path
import socket
import sqlite3
import sys
from uuid import UUID

from pal.channel.contracts import ChannelDeliveryError, EndpointConfig, ResponseHandle
from pal.foundation.sidecar import (
    SidecarEndpoint, dispatch_sidecar_request, handle_sidecar_client, pack_sidecar_message,
    read_sidecar_message,
)
from pal.plugins_builtin.native_service_guard import reclaim_manager_socket

from .hub import CompanionHub
from .pairing import atomic_private_bytes, magicdns_host
from .phone import ResidentEndpoint


async def hostname():
    proc = await asyncio.create_subprocess_exec("tailscale", "status", "--json",
                                               stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)
    try:
        out, _ = await asyncio.wait_for(proc.communicate(), 5)
    finally:
        if proc.returncode is None:
            proc.kill()
            await proc.wait()
    if proc.returncode:
        raise ValueError("Tailscale unavailable")
    return magicdns_host(json.loads(out))


class NativeHub(CompanionHub):
    def __init__(self, config, writer):
        self.root = Path(config["root"])
        self.name = config["endpoint"]
        self.metadata = config["metadata"]
        self.bindings = config.get("bindings")
        super().__init__(self.root, None, bind_host=self.metadata.get("bind_host", "127.0.0.1"),
                         bind_port=int(self.metadata.get("bind_port", 8767)))
        self.writer = writer
        self.pending = {}
        self.phones = {}
        self.menu = config["menu"]
        self.base = self.root / "data/channel" / self.name
        self.rpc = SidecarEndpoint(self.root, "android_companion")
        self.manager_server = None

    def send(self, kind, **values):
        self.writer.write(pack_sidecar_message({"kind": kind, **values}))

    async def admit(self, device, request, text):
        if len(self.pending) >= 64:
            return False
        promise = self.pending[request] = asyncio.get_running_loop().create_future()
        try:
            self.send("input", request=request, device=device, text=text)
            return await promise
        finally:
            self.pending.pop(request, None)

    def catalog(self):
        return {"commands": [{"command": name, "description": text} for name, text in self.menu]}

    async def mount(self, directory, path, device):
        if directory.is_symlink() or any((directory / k).is_symlink() for k in ("token", "device", "view.jsonl")):
            raise ValueError("Invalid Companion directory")
        if str(UUID(device)) != device or (directory / "device").read_text().strip() != device:
            raise ValueError("Invalid phone identity")
        phone = ResidentEndpoint(endpoint=EndpointConfig(self.name, "android_companion", "phone:" + device),
                                 paired=True, data_root=directory, hub=self,
                                 binding_metadata={"channel_path": path, "device_id": device})
        phone.apply_control_catalog(self.catalog())
        await phone.start_async()
        self.phones[device] = phone
        return phone

    def separately_managed(self, device):
        if self.bindings is not None:
            # The attachment includes disabled and detached entries too.
            return any(name == device.endpoint_id or key == "phone:" + device.device_id for name, key in self.bindings)
        with closing(sqlite3.connect((self.root / "pal.sqlite3").as_uri() + "?mode=ro", uri=True)) as db:
            return db.execute("SELECT 1 FROM channel_endpoints WHERE endpoint_id=? OR binding_key=?",
                              (device.endpoint_id, "phone:" + device.device_id)).fetchone() is not None

    async def _register(self, device):
        # Pairing cannot override a separately managed (including disabled) endpoint.
        if self.separately_managed(device):
            raise ValueError("Phone already managed")
        existing = self.phones.get(device.device_id)
        if existing:
            if existing._device not in self.registry.all() or existing.binding_metadata["channel_path"] != device.channel_path:
                raise ValueError("Reserved device")
            return existing
        if len(self.phones) >= 32:
            raise ValueError("Phone capacity reached")
        directory = self.base / "phones" / device.device_id
        if directory.is_symlink() or directory.parent.is_symlink():
            raise ValueError("Invalid phone path")
        atomic_private_bytes(directory / "device", device.device_id.encode())
        return await self.mount(directory, device.channel_path, device.device_id)

    async def control(self, method, params):
        if method != "open_pairing" or params or not self.server:
            raise ValueError("Invalid Companion operation")
        try:
            host = await hostname()
        except (ValueError, OSError, TimeoutError):
            return {"message": "请先在 Pal 主机启用 Tailscale 和 MagicDNS，再获取手机配对码。"}
        async with self.pairing_lock:
            return {"message": f"手机设置 → 配对 Pal\n主机：{host}:{self.bind_port}\n配对码：{self.gate.open()}\n5 分钟内有效，仅可使用一次。"}

    async def client(self, reader, writer):
        await handle_sidecar_client(reader, writer, lambda req: dispatch_sidecar_request(req, self.control))

    async def start(self):
        if self.base.is_symlink() or (self.base / "phones").is_symlink():
            raise ValueError("Invalid Companion directory")
        if not (self.base / "token").is_file():
            raise ValueError("Primary phone is not paired")
        primary = (self.base / "device").read_text().strip()
        await self.mount(self.base, self.metadata.get("channel_path", "/v1/channel"), primary)
        self.bind_port = self.server.sockets[0].getsockname()[1]
        for device in self.registry.all().values():
            directory = self.base / "phones" / device.device_id
            if directory.is_dir() and device.device_id != primary and not self.separately_managed(device):
                await self.mount(directory, device.channel_path, device.device_id)
        self.rpc.runtime_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
        reclaim_manager_socket(self.root, self.rpc.name, self.rpc.socket_path, self.rpc.port_path)
        self.manager_server = await asyncio.start_unix_server(self.client, path=self.rpc.socket_path)
        self.send("ready", port=self.bind_port)

    async def stop(self):
        if self.manager_server:
            self.manager_server.close()
            await self.manager_server.wait_closed()
        for promise in self.pending.values():
            if not promise.done():
                promise.cancel()
        for phone in list(self.phones.values()):
            await phone.stop_async()

    async def dispatch(self, msg):
        kind = msg["kind"]
        if kind == "admission":
            self.pending[msg["request"]].set_result(msg["accepted"])
        elif kind == "present":
            target = msg["target"]
            try:
                phone = self.phones[target["device_id"]]
                await phone.present(ResponseHandle(self.name, target), msg["frames"], msg["mode"])
            except (KeyError, ChannelDeliveryError, BufferError, asyncio.QueueFull):
                self.send("receipt", ok=False)
            else:
                self.send("receipt", ok=True)
        elif kind == "menu":
            self.menu = msg["menu"]
            for phone in self.phones.values():
                phone.apply_control_catalog(self.catalog())
        elif kind == "event":
            for phone in self.phones.values():
                if msg["topic"] == "snapshot":
                    phone._display_runtime(msg["event"])
                else:
                    phone.on_core_event(msg["topic"], msg["event"])
        else:
            raise ValueError("Unknown Companion RPC")


async def main(fd):
    os.umask(0o077)
    reader, writer = await asyncio.open_connection(sock=socket.socket(fileno=fd))
    hub = NativeHub(await read_sidecar_message(reader), writer)
    try:
        await hub.start()
        while True:
            await hub.dispatch(await read_sidecar_message(reader))
            await writer.drain()
    except asyncio.IncompleteReadError:
        pass
    finally:
        await hub.stop()
        writer.close()


if __name__ == "__main__":
    asyncio.run(main(int(sys.argv[1])))
