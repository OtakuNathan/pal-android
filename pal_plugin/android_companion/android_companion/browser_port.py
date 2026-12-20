"""A paired-device transport. Neither a bearer nor a destination comes from a tool."""
from __future__ import annotations

import asyncio
import http.client
import json
import os
from pathlib import Path
import re
from uuid import UUID

from pairing import DeviceRegistry


def exchange(phone, operation: str, body: bytes) -> bytes:
    # Origins are the peer-bound MagicDNS names from the pairing ceremony.
    if not re.fullmatch(r"(?:[a-zA-Z0-9-]+\.)+ts\.net", phone.dns_name):
        raise ValueError("Invalid paired phone address")
    verb, path = ("GET", "/v1/device") if operation == "describe" else ("POST", "/v1/control")
    client = http.client.HTTPConnection(phone.dns_name, 8780, timeout=5 if verb == "GET" else 90)
    try:
        client.request(verb, path, body or None, headers={"Content-Type": "application/json", "Accept": "application/json",
                                                       "Authorization": "Bearer " + phone.rpc_token})
        reply = client.getresponse()
        payload = reply.read(16 * 1024 * 1024 + 1)
        if len(payload) > 16 * 1024 * 1024 or reply.status != 200:
            raise ValueError("Android transport refused")
        return payload
    finally:
        client.close()


async def browser(peer: str, message: bytes) -> bytes:
    if peer != "android_browser" or len(message) > 65536 + 128:
        raise PermissionError("Android transport not granted")
    devices = DeviceRegistry(Path(os.environ["PAL_PLUGIN_STATE"])).all()
    if message == b"devices":
        return json.dumps([[str(UUID(item.device_id)), item.name] for item in devices.values()]).encode()
    head, separator, body = message.partition(b"\n")
    operation, identifier = head.decode("ascii").split(" ")
    if (not separator or operation not in ("describe", "control") or len(body) > 65536
            or (operation == "control") != bool(body)):
        raise ValueError("Invalid phone request")
    phone = devices[str(UUID(identifier))]
    return await asyncio.to_thread(exchange, phone, operation, body)
