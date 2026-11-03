"""Phone-initiated pairing. Network addresses come from the tailnet identity."""
from __future__ import annotations

import asyncio
import json
import os
import re
import secrets
import threading
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path
from uuid import UUID, uuid4


@dataclass(frozen=True)
class PairRequest:
    device_id: str
    name: str
    code: str = field(repr=False)
    rpc_token: str = field(repr=False)

    @classmethod
    def decode(cls, raw: str) -> PairRequest:
        if not isinstance(raw, str) or len(raw) > 4096:
            raise ValueError("invalid pairing frame")
        value = json.loads(raw)
        if (not isinstance(value, dict) or value.keys() != {"v", "type", "device_id", "name", "code", "rpc_token"}
                or type(value["v"]) is not int or value["v"] != 1 or value["type"] != "pair"):
            raise ValueError("unsupported pairing frame")
        if not isinstance(value["device_id"], str):
            raise ValueError("invalid device id")
        device = str(UUID(value["device_id"]))
        if not isinstance(value["name"], str) or not 1 <= len(value["name"].strip()) <= 80:
            raise ValueError("invalid device name")
        if not isinstance(value["code"], str) or not re.fullmatch(r"[0-9]{8}", value["code"]):
            raise ValueError("pairing code must contain eight digits")
        if not isinstance(value["rpc_token"], str) or not re.fullmatch(r"[0-9a-f]{64}", value["rpc_token"]):
            raise ValueError("invalid phone RPC credential")
        return cls(device, value["name"].strip(), value["code"], value["rpc_token"])


@dataclass(frozen=True)
class TailnetPeer:
    node_id: str
    dns_name: str


def magicdns_host(status: dict) -> str:
    tailnet = status.get("CurrentTailnet")
    if status.get("BackendState") != "Running" or not isinstance(tailnet, dict) or not tailnet.get("MagicDNSEnabled"):
        raise ValueError("Tailscale and MagicDNS must be enabled")
    node = status.get("Self") or {}
    name = node.get("DNSName")
    if not isinstance(name, str) or not name.rstrip(".").endswith(".ts.net"):
        raise ValueError("the Pal host has no MagicDNS name")
    return name.rstrip(".")


def peer_from_whois(value: dict) -> TailnetPeer:
    node = value.get("Node", {})
    name = str(node.get("Name", "")).rstrip(".").lower()
    identity = node.get("StableID")
    if (not isinstance(identity, str) or not identity
            or not name.endswith(".ts.net") or len(name) > 253
            or not all(re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", label) for label in name.split("."))):
        raise ValueError("a recognized Tailscale node with MagicDNS is required")
    return TailnetPeer(identity, name)


async def tailscale_peer(address: str) -> TailnetPeer:
    process = await asyncio.create_subprocess_exec(
        "tailscale", "whois", "--json", address,
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL,
    )
    try:
        stdout, _ = await asyncio.wait_for(process.communicate(), 5)
    except BaseException:
        process.kill()
        await process.wait()
        raise
    if process.returncode != 0 or len(stdout) > 1024 * 1024:
        raise ValueError("the connecting phone is not a recognized Tailscale node")
    return peer_from_whois(json.loads(stdout))


class PairingGate:
    """One bounded, single-use pairing window; never the channel bearer token."""

    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self.lock = threading.Lock()
        self.code = ""
        self.deadline = 0.0
        self.attempts = 0

    def open(self) -> str:
        with self.lock:
            self.code = f"{secrets.randbelow(100_000_000):08d}"
            self.deadline = self.clock() + 300
            self.attempts = 5
            return self.code

    def consume(self, code: str) -> None:
        with self.lock:
            if not self.code or self.clock() >= self.deadline or self.attempts <= 0:
                raise ValueError("pairing window is closed; request a new code from Pal")
            self.attempts -= 1
            if not secrets.compare_digest(self.code, code):
                raise ValueError("incorrect pairing code")
            self.code = ""


@dataclass(frozen=True)
class PairedDevice:
    device_id: str
    name: str
    node_id: str
    dns_name: str
    rpc_token: str = field(repr=False)

    @property
    def endpoint_id(self) -> str:
        return "android_" + UUID(self.device_id).hex

    @property
    def channel_path(self) -> str:
        return "/v1/channel/" + self.device_id


def atomic_private_json(path: Path, value: dict) -> None:
    atomic_private_bytes(path, json.dumps(value, ensure_ascii=False).encode("utf-8"))


def atomic_private_bytes(path: Path, value: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    temporary = path.with_name(f".{path.name}.{uuid4().hex}.tmp")
    try:
        descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(value)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
        descriptor = os.open(path.parent, os.O_RDONLY)
        try:
            os.fsync(descriptor)
        finally:
            os.close(descriptor)
    finally:
        temporary.unlink(missing_ok=True)


class DeviceRegistry:
    def __init__(self, runtime_root: Path):
        self.path = runtime_root / "data/android_companion/devices.json"

    def all(self) -> dict[str, PairedDevice]:
        if not self.path.exists():
            return {}
        value = json.loads(self.path.read_text())
        if value.keys() != {"v", "devices"} or type(value["v"]) is not int or value["v"] != 1:
            raise ValueError("unsupported Android device registry")
        devices = [PairedDevice(**item) for item in value["devices"]]
        if len({item.device_id for item in devices}) != len(devices):
            raise ValueError("duplicate Android device identity")
        return {item.device_id: item for item in devices}

    def candidate(self, request: PairRequest, peer: TailnetPeer) -> PairedDevice:
        existing = self.all().get(request.device_id)
        if existing is not None and existing.node_id != peer.node_id:
            raise ValueError("this device identity belongs to another Tailscale node")
        return PairedDevice(request.device_id, request.name, peer.node_id, peer.dns_name, request.rpc_token)

    def save(self, device: PairedDevice) -> None:
        devices = self.all()
        devices[device.device_id] = device
        atomic_private_json(self.path, {"v": 1, "devices": [asdict(item) for item in devices.values()]})
